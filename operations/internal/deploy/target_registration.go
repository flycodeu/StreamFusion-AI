package deploy

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"runtime"
)

func InitTarget(root, controller, target, socket, dockerBinary string) error {
	if runtime.GOOS != "linux" || os.Geteuid() != 0 {
		return errors.New("LINUX_ROOT_REQUIRED")
	}
	if !ValidRoot(root) || !ID.MatchString(controller) || !ID.MatchString(target) || !filepath.IsAbs(socket) || filepath.Clean(socket) != socket {
		return errors.New("TARGET_IDENTITY_OR_PATH_INVALID")
	}
	if e := secureAncestors(filepath.Dir(root)); e != nil {
		return e
	}
	if !filepath.IsAbs(dockerBinary) || filepath.Clean(dockerBinary) != dockerBinary {
		return errors.New("DOCKER_BINARY_PATH_INVALID")
	}
	// Native service management does not require Docker to be installed. Its
	// configured parent must already be protected; an installed binary is checked
	// here and again before every actual Docker invocation.
	if e := secureAncestors(filepath.Dir(dockerBinary)); e != nil {
		return e
	}
	if e := secureAncestors(dockerBinary); e != nil && !os.IsNotExist(e) {
		return e
	}
	if _, e := os.Lstat(root); !os.IsNotExist(e) {
		return errors.New("TARGET_ROOT_EXISTS")
	}
	if e := os.Mkdir(root, 0755); e != nil {
		return e
	}
	// The installer deliberately uses umask 077. Set public control-path modes
	// explicitly so the SSH account can traverse and verify this fixed binary.
	if e := os.Chmod(root, 0755); e != nil {
		return e
	}
	for _, d := range []string{"jobs", "instances", "packages"} {
		if e := os.Mkdir(filepath.Join(root, d), 0700); e != nil {
			return e
		}
	}
	source, e := os.Executable()
	if e != nil {
		return e
	}
	src, e := os.Open(source)
	if e != nil {
		return e
	}
	defer src.Close()
	dst, e := os.OpenFile(filepath.Join(root, "executor"), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0755)
	if e != nil {
		return e
	}
	_, e = io.Copy(dst, src)
	if e == nil {
		e = dst.Chmod(0755)
	}
	if e == nil {
		e = dst.Sync()
	}
	ce := dst.Close()
	if e != nil {
		return e
	}
	if ce != nil {
		return ce
	}
	return atomicJSON(filepath.Join(root, "owner.json"), Owner{1, Version, controller, target, socket, dockerBinary})
}
