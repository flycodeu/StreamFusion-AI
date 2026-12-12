package controller

import (
	"context"
	"slices"
	"time"

	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

type softwareInstallProgress struct {
	phase    string
	name     string
	transfer *installTransferStatus
}

type installTransferStatus struct {
	deploy.InstallTransfer
	ObservedAt   string `json:"observedAt"`
	LastChangeAt string `json:"lastChangeAt"`
}

func (h *HTTP) recordSoftwareInstallProgress(req deploy.Request, result deploy.Result, at string) {
	previous, _ := h.installProgress.Load(req.JobID)
	last, _ := previous.(softwareInstallProgress)
	progress := softwareInstallProgress{phase: result.Phase, name: softwareInstallPhaseName(req, result.Phase)}
	if sample, total := result.InstallTransfer, deploy.InstallTransferTotal(req); sample != nil && total > 0 &&
		sample.TotalBytes == total && sample.ReceivedBytes >= 0 && sample.ReceivedBytes <= total {
		progress.transfer = &installTransferStatus{InstallTransfer: *sample, ObservedAt: at, LastChangeAt: at}
		if last.phase == result.Phase && last.transfer != nil && last.transfer.ReceivedBytes == sample.ReceivedBytes {
			progress.transfer.LastChangeAt = last.transfer.LastChangeAt
		}
	} else if last.phase == result.Phase {
		// Preserve the last observation through a temporary gap. Its timestamp
		// lets the page show that the progress data is no longer current.
		progress.transfer = last.transfer
	}
	h.installProgress.Store(req.JobID, progress)
}

func softwareInstallPhaseName(req deploy.Request, phase string) string {
	i := req.Installation
	if i == nil || !serviceinstall.IsBuiltinCommand(i.Definition) {
		return ""
	}
	for _, step := range i.Definition.Commands.Steps {
		if step.ID == phase && (step.Phase == "INSTALL" || step.Phase == "VERIFY") &&
			(step.RuntimeMode == "" || step.RuntimeMode == i.Config.Mode()) &&
			(len(step.SourceModes) == 0 || slices.Contains(step.SourceModes, i.Source.Type)) {
			return step.Name
		}
	}
	return ""
}

func (h *HTTP) pollProgress(ctx context.Context, t target, req deploy.Request) {
	ticker := time.NewTicker(2 * time.Second)
	defer ticker.Stop()
	req.Action = "PROGRESS"
	req.Candidate, req.Baseline = nil, nil
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			callCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
			var result deploy.Result
			err := h.store.callTarget(callCtx, t, req, "", &result)
			cancel()
			if err != nil || !validJobProgress(req, result) {
				continue
			}
			at := Now()
			if req.Installation != nil {
				h.recordSoftwareInstallProgress(req, result, at)
			}
			h.store.mu.Lock()
			_, _ = h.store.DB.Exec("UPDATE jobs SET phase=?,updated_at=? WHERE id=? AND status='RUNNING'", result.Phase, at, req.JobID)
			h.store.mu.Unlock()
		}
	}
}

func validJobProgress(req deploy.Request, result deploy.Result) bool {
	if result.ProtocolVersion != 1 || result.ExecutorVersion != deploy.Version || result.ControllerID != req.ControllerID || result.TargetID != req.TargetID || result.JobID != req.JobID || result.InputHash != req.InputHash {
		return false
	}
	// Checkpoints are observations, never terminal receipts. Keep final state
	// changes in the existing commit/reconcile path.
	switch result.Phase {
	case "TRANSFER", "IMPORT", "ACTIVATE", "HEALTH", "RECOVERY", "PREFLIGHT", "PULLING", "VERIFYING", "VERSION_CHECK", "RECORDED", "REMOVING",
		"SOFTWARE_PREFLIGHT", "SERVICE_HOST_TERMINAL", "SERVICE_IMAGE_PULL", "SERVICE_IMAGE_TRANSFER", "SERVICE_IMAGE_LOAD", "SERVICE_IMAGE_VERIFY", "SERVICE_CONFIGURE", "SERVICE_CREATE", "SERVICE_INITIALIZING", "SERVICE_HEALTH",
		"DOCKER_MATERIAL", "DOCKER_PACKAGES_APPLY", "OFFICIAL_REFRESH", "OFFICIAL_PLAN_VERIFY", "OFFICIAL_PACKAGES_APPLY",
		"NATIVE_MATERIAL", "NATIVE_DOWNLOAD", "NATIVE_VERIFY", "NATIVE_START", "NATIVE_FFMPEG_CONFIGURE", "NATIVE_FFMPEG_BUILD", "NATIVE_PYTHON_CONFIGURE", "NATIVE_PYTHON_BUILD", "NATIVE_PYTHON_INSTALL", "NATIVE_REDIS_BUILD", "NATIVE_NGINX_CONFIGURE", "NATIVE_NGINX_BUILD", "NATIVE_ZLM_CONFIGURE", "NATIVE_ZLM_BUILD",
		"CONFIGURATION_STOP", "CONFIGURATION_CREATE", "COMMAND_ARTIFACT_TRANSFER", "COMMAND_INSTALL", "COMMAND_VERIFY", "COMMAND_UNINSTALL", "COMMAND_DELETE_DATA",
		"MANAGEMENT_EXECUTE", "MANAGEMENT_VERIFY", "MANAGEMENT_ROLLBACK":
		return true
	}
	return softwareInstallPhaseName(req, result.Phase) != ""
}
