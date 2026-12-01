package deploy

import (
	"bufio"
	"errors"
	"io"

	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

func ExecutorRequestLimit(req Request) int {
	if req.MavenConfig != nil || req.AppConfig != nil || req.ProjectDeployment != nil {
		return 256 << 10
	}
	if req.Management != nil && req.Management.ConfigFile != nil && req.Management.ValidateConfigurationFile() == nil {
		return 256 << 10
	}
	if req.Management != nil && managementRebind(req) && req.Management.Installation != nil && req.Management.Validate() == nil {
		return 128 << 10
	}
	return 64 << 10
}

// Ordinary requests retain the 64 KiB boundary. Rebinds allow 128 KiB; signed
// configuration-file requests allow 256 KiB for the encrypted and live payloads.
func ReadExecutorRequest(input io.Reader) (Request, *bufio.Reader, error) {
	br := bufio.NewReaderSize(io.LimitReader(input, max(PreviewArchiveLimit, serviceinstall.ArchiveLimit)+(256<<10)), 256<<10)
	line, err := br.ReadSlice('\n')
	var req Request
	if err != nil || len(line) > 256<<10 {
		return req, br, errors.New("ENVELOPE_INVALID")
	}
	if err = StrictJSON(line, &req); err != nil {
		return req, br, err
	}
	if len(line) > ExecutorRequestLimit(req) {
		return req, br, errors.New("ENVELOPE_INVALID")
	}
	return req, br, nil
}
