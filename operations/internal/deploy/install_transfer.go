package deploy

import (
	"os"
	"path/filepath"

	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

// InstallTransferTotal returns zero for transfers without a trusted total.
func InstallTransferTotal(req Request) int64 {
	i := req.Installation
	if i == nil {
		return 0
	}
	if i.Source.TargetDownload(i.Config) && i.Definition.Native != nil {
		var total int64
		for _, part := range i.Definition.Native.Parts {
			if part.ByteSize <= 0 || part.ByteSize > serviceinstall.ArchiveLimit-total {
				return 0
			}
			total += part.ByteSize
		}
		return total
	}
	if i.Source.Type == "ARCHIVE" || i.Source.Type == "ONLINE" {
		return i.Source.ByteSize
	}
	return 0
}

func (x *executor) readInstallTransfer(req Request, dir, phase string) *InstallTransfer {
	total := InstallTransferTotal(req)
	if total <= 0 {
		return nil
	}
	if phase == "NATIVE_DOWNLOAD" {
		return x.readNativeDownloadTransfer(req, dir, total)
	}
	var file string
	switch phase {
	case "INSTALL_MATERIAL_DOCKER", "SERVICE_IMAGE_TRANSFER":
		file = "service-image.partial"
	case "COMMAND_ARTIFACT_TRANSFER":
		file = "command-artifact"
	case "INSTALL_MATERIAL_NATIVE", "NATIVE_MATERIAL", "DOCKER_MATERIAL":
		if req.Installation.Source.TargetDownload(req.Installation.Config) {
			return nil
		}
		file = "native-material"
	default:
		return nil
	}
	if secureAncestors(dir) != nil {
		return nil
	}
	info, err := os.Lstat(filepath.Join(dir, file))
	if err != nil || !info.Mode().IsRegular() || info.Size() > total {
		return nil
	}
	return &InstallTransfer{ReceivedBytes: info.Size(), TotalBytes: total}
}

func (x *executor) readNativeDownloadTransfer(req Request, dir string, total int64) *InstallTransfer {
	i := req.Installation
	d := i.Definition
	if !i.Source.TargetDownload(i.Config) || d.Native == nil {
		return nil
	}
	cache := filepath.Join(dir, "native-download")
	if d.Key == "docker" {
		cache = x.dockerDownloadCache(d)
	}
	if secureAncestors(cache) != nil {
		return nil
	}
	var received int64
	for _, part := range d.Native.Parts {
		info, err := os.Lstat(filepath.Join(cache, part.Name))
		if os.IsNotExist(err) {
			continue
		}
		if err != nil || !info.Mode().IsRegular() || info.Size() > part.ByteSize {
			return nil
		}
		received += info.Size()
	}
	return &InstallTransfer{ReceivedBytes: received, TotalBytes: total}
}
