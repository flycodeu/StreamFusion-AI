package deploy

import (
	"archive/tar"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"github.com/streamfusion-ai/operations/internal/serviceinstall"
	"io"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"strings"
	"time"
)

func nativeBinaryRelative(d serviceinstall.Definition) string {
	return serviceinstall.NativeBinaryRelative(d)
}

func existingServiceParent(value string) string {
	for {
		if _, err := os.Lstat(value); err == nil {
			return value
		}
		parent := filepath.Dir(value)
		if parent == value {
			return value
		}
		value = parent
	}
}

func fileSHA(filename string) (string, error) {
	f, err := os.Open(filename)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err = io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func (x *executor) receiveNativeMaterial(req Request, dir string) (map[string]string, error) {
	i := req.Installation
	if i.Source.TargetDownload(i.Config) {
		ctx, cancel := context.WithTimeout(context.Background(), nativeDeadline(req))
		defer cancel()
		return x.downloadNativeMaterial(ctx, req, dir)
	}
	if x.installationInput == nil || i.Source.ByteSize < 1 || !Hex.MatchString(i.Source.SHA256) {
		return nil, errors.New("NATIVE_MATERIAL_REQUIRED")
	}
	archive := filepath.Join(dir, "native-material")
	if err := receiveInstallArchive(archive, x.installationInput, i.Source.ByteSize, req.ResumeOffset); err != nil {
		return nil, errors.New("NATIVE_MATERIAL_TRANSFER_FAILED")
	}
	if _, err := serviceinstall.ValidateMaterial(archive, i.Source.SHA256, i.Source.ByteSize, i.Definition, "NATIVE"); err != nil {
		return nil, err
	}
	parts := map[string]string{}
	if len(i.Definition.Native.Parts) == 1 {
		parts[i.Definition.Native.Parts[0].Name] = archive
		return parts, nil
	}
	input, err := os.Open(archive)
	if err != nil {
		return nil, err
	}
	defer input.Close()
	reader := tar.NewReader(input)
	for {
		header, err := reader.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return nil, err
		}
		out := filepath.Join(dir, header.Name)
		file, err := os.OpenFile(out, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0600)
		if err != nil {
			return nil, err
		}
		_, err = io.Copy(file, reader)
		if err == nil {
			err = file.Sync()
		}
		closeErr := file.Close()
		if err == nil {
			err = closeErr
		}
		if err != nil {
			return nil, err
		}
		parts[header.Name] = out
	}
	return parts, nil
}

func (x *executor) downloadNativeMaterial(ctx context.Context, req Request, dir string) (map[string]string, error) {
	d := req.Installation.Definition
	if d.Native == nil {
		return nil, errors.New("NATIVE_RECIPE_UNAVAILABLE")
	}
	var downloadBytes uint64
	for _, part := range d.Native.Parts {
		downloadBytes += uint64(part.ByteSize)
	}
	if free, err := availableBytes(dir); err != nil || free < downloadBytes {
		return nil, errors.New("SERVICE_SPACE_INSUFFICIENT")
	}
	if err := x.checkpoint(req, "NATIVE_DOWNLOAD"); err != nil {
		return nil, err
	}
	for _, part := range d.Native.Parts {
		x.appendServiceLog(req, "NATIVE_DOWNLOAD", "下载来源: "+part.URL+"\n")
	}
	cache := filepath.Join(dir, "native-download")
	if d.Key == "docker" {
		cache = x.dockerDownloadCache(d)
	}
	parts, err := serviceinstall.DownloadNativeParts(ctx, d, cache, func(name string, size, total int64) {
		x.appendServiceLog(req, "NATIVE_DOWNLOAD", fmt.Sprintf("%s: %d / %d bytes\n", name, size, total))
	})
	if err != nil {
		if err.Error() == "NATIVE_DOWNLOAD_INTERRUPTED" {
			x.appendServiceLog(req, "NATIVE_DOWNLOAD", "下载中断，尚未安装软件包。重新安装时将校验并复用可用缓存\n")
		}
		return nil, err
	}
	if err = x.checkpoint(req, "NATIVE_VERIFY"); err != nil {
		return nil, err
	}
	x.appendServiceLog(req, "NATIVE_VERIFY", "安装文件 SHA-256 校验通过\n")
	return parts, nil
}

func (x *executor) dockerDownloadCache(d serviceinstall.Definition) string {
	return filepath.Join(x.root, "packages", "docker-debs-"+Digest(d.Native.Parts))
}

// STATUS holds the target lock. Reuse the same durable preparation checks
// as continuation so a lost response after package mutation stays unresolved.
func (x *executor) interruptedNativeDownload(req Request, dir string) (Result, bool) {
	i := req.Installation
	var progress Result
	if i.Definition.Native == nil || readJSON(filepath.Join(dir, "progress.json"), &progress) != nil ||
		progress.JobID != req.JobID || progress.InputHash != req.InputHash || progress.Phase != "NATIVE_DOWNLOAD" {
		return Result{}, false
	}
	if _, err := x.installResumeOffset(req, dir); err != nil {
		return Result{}, false
	}
	if i.Definition.Key == "docker" {
		old := filepath.Join(dir, "native-download")
		cache := x.dockerDownloadCache(i.Definition)
		if nativeDownloadCacheSafe(old, i.Definition) {
			if _, err := os.Lstat(cache); os.IsNotExist(err) {
				// The next download hashes each complete part and checks any
				// partial part after resuming it from the vendor.
				if err = os.Rename(old, cache); err != nil {
					x.appendServiceLog(req, "NATIVE_DOWNLOAD", "旧缓存保留在原作业目录")
				}
			}
		}
	}
	x.appendServiceLog(req, "NATIVE_DOWNLOAD", "已核对下载中断，软件包安装尚未开始")
	result := softwareResult(req)
	result.Status, result.Phase, result.ErrorCode = "FAILED", "INSTALL_TRANSFER_INTERRUPTED", "NATIVE_DOWNLOAD_INTERRUPTED"
	return result, true
}

// extractNativePart only consumes already hash-verified vendor bytes. All links
// are deferred until regular files exist, and every link target stays in root.
func extractNativePart(ctx context.Context, part serviceinstall.NativePart, archive, destination string) error {
	if err := os.MkdirAll(destination, 0700); err != nil {
		return err
	}
	f, err := os.Open(archive)
	if err != nil {
		return err
	}
	defer f.Close()
	archiveInfo, err := f.Stat()
	if err != nil || archiveInfo.Size() <= 0 {
		return errors.New("NATIVE_ARCHIVE_EMPTY")
	}
	expansionLimit := min(int64(8<<30), archiveInfo.Size()*200)
	var input io.Reader = f
	var gz *gzip.Reader
	var cmd *exec.Cmd
	if part.Format == "TAR_GZIP" {
		gz, err = gzip.NewReader(f)
		if err != nil {
			return errors.New("NATIVE_ARCHIVE_GZIP_INVALID")
		}
		defer gz.Close()
		input = gz
	} else if part.Format == "TAR_XZ" || part.Format == "DEB" {
		if part.Format == "DEB" {
			cmd = exec.CommandContext(ctx, "/usr/bin/dpkg-deb", "--fsys-tarfile", archive)
		} else {
			cmd = exec.CommandContext(ctx, "/usr/bin/xz", "--decompress", "--stdout", "--single-stream", archive)
		}
		boundPackageCommand(cmd)
		out, err := cmd.StdoutPipe()
		if err != nil {
			return err
		}
		defer out.Close()
		cmd.Stderr = &cappedBuffer{limit: 4096}
		if err = cmd.Start(); err != nil {
			return err
		}
		input = out
	} else {
		return errors.New("NATIVE_ARCHIVE_FORMAT_INVALID")
	}
	reader := tar.NewReader(io.LimitReader(input, 8<<30))
	var expanded int64
	type link struct {
		name, target string
		hard         bool
	}
	links := []link{}
	seen := map[string]bool{}
	fail := func(err error) error {
		if cmd != nil {
			_ = cmd.Process.Kill()
			_ = cmd.Wait()
		}
		return err
	}
	for count := 0; ; count++ {
		header, nextErr := reader.Next()
		if nextErr == io.EOF {
			break
		}
		if nextErr != nil {
			return fail(errors.New("NATIVE_ARCHIVE_CORRUPT"))
		}
		if (header.Name == "." || header.Name == "./") && header.Typeflag == tar.TypeDir {
			continue
		}
		name, err := nativeArchiveName(header.Name, part.StripComponents)
		if err != nil {
			return fail(err)
		}
		if name == "" {
			continue
		}
		if count > 50000 || seen[name] || header.Size < 0 {
			return fail(errors.New("NATIVE_ARCHIVE_ENTRY_LIMIT"))
		}
		seen[name] = true
		expanded += header.Size
		if expanded > expansionLimit {
			return fail(errors.New("NATIVE_ARCHIVE_EXPANSION_LIMIT"))
		}
		target := filepath.Join(destination, filepath.FromSlash(name))
		if err = ensureExtractionParent(destination, filepath.Dir(target)); err != nil {
			return fail(err)
		}
		mode := os.FileMode(header.Mode) & 0755
		mode &^= 0022
		switch header.Typeflag {
		case tar.TypeDir:
			if err = os.MkdirAll(target, 0700); err != nil {
				return fail(err)
			}
		case tar.TypeReg, tar.TypeRegA:
			file, openErr := os.OpenFile(target, os.O_CREATE|os.O_EXCL|os.O_WRONLY, mode|0400)
			if openErr != nil {
				return fail(openErr)
			}
			_, copyErr := io.Copy(file, reader)
			closeErr := file.Close()
			if copyErr != nil {
				return fail(copyErr)
			}
			if closeErr != nil {
				return fail(closeErr)
			}
		case tar.TypeSymlink:
			if filepath.IsAbs(header.Linkname) || strings.ContainsAny(header.Linkname, "\\\x00\r\n") {
				return fail(errors.New("NATIVE_ARCHIVE_LINK_FORBIDDEN"))
			}
			resolved := path.Clean(path.Join(path.Dir(name), header.Linkname))
			if resolved == ".." || strings.HasPrefix(resolved, "../") {
				return fail(errors.New("NATIVE_ARCHIVE_LINK_FORBIDDEN"))
			}
			links = append(links, link{name: name, target: header.Linkname})
		case tar.TypeLink:
			linked, err := nativeArchiveName(header.Linkname, part.StripComponents)
			if err != nil || linked == "" {
				return fail(errors.New("NATIVE_ARCHIVE_LINK_FORBIDDEN"))
			}
			links = append(links, link{name: name, target: linked, hard: true})
		default:
			return fail(errors.New("NATIVE_ARCHIVE_SPECIAL_FORBIDDEN"))
		}
	}
	// Drain the decoder to check its checksum and bounded trailing padding.
	if n, drainErr := io.Copy(io.Discard, io.LimitReader(input, (1<<20)+1)); drainErr != nil || n > 1<<20 {
		err = errors.New("NATIVE_ARCHIVE_TRAILING_LIMIT")
		return fail(err)
	}
	if cmd != nil {
		if err = cmd.Wait(); err != nil {
			return errors.New("NATIVE_ARCHIVE_XZ_INVALID")
		}
	}
	for _, item := range links {
		name := filepath.Join(destination, filepath.FromSlash(item.name))
		if err = ensureExtractionParent(destination, filepath.Dir(name)); err != nil {
			return err
		}
		if item.hard {
			target := filepath.Join(destination, filepath.FromSlash(item.target))
			if err = ensureExtractionParent(destination, filepath.Dir(target)); err != nil {
				return err
			}
			info, statErr := os.Lstat(target)
			if statErr != nil || !info.Mode().IsRegular() {
				return errors.New("NATIVE_ARCHIVE_LINK_FORBIDDEN")
			}
			err = os.Link(target, name)
		} else {
			err = os.Symlink(filepath.FromSlash(item.target), name)
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func nativeArchiveName(value string, strip int) (string, error) {
	if value == "" || strings.HasPrefix(value, "/") || strings.ContainsAny(value, "\\\x00\r\n") || strings.Contains(value, ":") {
		return "", errors.New("NATIVE_ARCHIVE_PATH_FORBIDDEN")
	}
	value = strings.TrimPrefix(value, "./")
	value = strings.TrimSuffix(value, "/")
	if path.Clean(value) != value || value == ".." || strings.HasPrefix(value, "../") {
		return "", errors.New("NATIVE_ARCHIVE_PATH_FORBIDDEN")
	}
	components := strings.Split(value, "/")
	if len(components) <= strip {
		return "", nil
	}
	return strings.Join(components[strip:], "/"), nil
}
func ensureExtractionParent(root, directory string) error {
	relative, err := filepath.Rel(root, directory)
	if err != nil || relative == ".." || strings.HasPrefix(relative, ".."+string(os.PathSeparator)) {
		return errors.New("NATIVE_ARCHIVE_PATH_FORBIDDEN")
	}
	current := root
	for _, component := range strings.Split(relative, string(os.PathSeparator)) {
		if component == "." || component == "" {
			continue
		}
		current = filepath.Join(current, component)
		if info, err := os.Lstat(current); os.IsNotExist(err) {
			if err = os.Mkdir(current, 0700); err != nil {
				return err
			}
		} else if err != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
			return errors.New("NATIVE_ARCHIVE_PARENT_FORBIDDEN")
		}
	}
	return nil
}

func nativeDeadline(req Request) time.Duration {
	limit := 30 * time.Minute
	if t, err := time.Parse(time.RFC3339, req.DeadlineAt); err == nil {
		limit = min(limit, time.Until(t))
	}
	return limit
}
