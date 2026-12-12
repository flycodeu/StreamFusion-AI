package deploy

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

func TestInstallProgressReportsArchiveBytesOnTarget(t *testing.T) {
	if os.Geteuid() != 0 {
		t.Skip("requires the protected root-owned target layout")
	}
	x, req := serviceRequestFixture(t)
	root, err := os.MkdirTemp("/var/lib", "sfops-transfer-progress-")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(root) })
	x.root = root
	req.Installation.Source = serviceinstall.Source{Type: "ARCHIVE", ByteSize: 6, SHA256: strings.Repeat("a", 64)}
	req.InputHash = ""
	req.InputHash = Digest(req)
	dir := filepath.Join(root, "jobs", req.JobID)
	if err = os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if err = atomicJSON(filepath.Join(dir, "intent.json"), req); err != nil {
		t.Fatal(err)
	}
	if err = x.checkpoint(req, "INSTALL_MATERIAL_DOCKER"); err != nil {
		t.Fatal(err)
	}
	req.Action = "PROGRESS"
	check := func(phase string, want *InstallTransfer) {
		t.Helper()
		var buf bytes.Buffer
		var result Result
		if err := x.readServiceInstallation(req, &buf); err != nil {
			t.Fatal(err)
		}
		if err := json.Unmarshal(buf.Bytes(), &result); err != nil {
			t.Fatal(err)
		}
		if result.Phase != phase || (want == nil) != (result.InstallTransfer == nil) || want != nil && *want != *result.InstallTransfer {
			t.Fatalf("unexpected %s progress: %s", phase, buf.String())
		}
	}
	archive := filepath.Join(dir, "service-image.partial")
	if err = receiveInstallArchive(archive, strings.NewReader("abc"), 6, 0); err == nil {
		t.Fatal("short transfer should leave a partial archive")
	}
	check("INSTALL_MATERIAL_DOCKER", &InstallTransfer{ReceivedBytes: 3, TotalBytes: 6})
	if err = receiveInstallArchive(archive, strings.NewReader("def"), 6, 3); err != nil {
		t.Fatal(err)
	}
	check("INSTALL_MATERIAL_DOCKER", &InstallTransfer{ReceivedBytes: 6, TotalBytes: 6})
	if err = x.checkpoint(req, "SERVICE_IMAGE_LOAD"); err != nil {
		t.Fatal(err)
	}
	check("SERVICE_IMAGE_LOAD", nil)
}
