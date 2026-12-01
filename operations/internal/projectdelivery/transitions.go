package projectdelivery

import (
	"errors"
	"regexp"
	"strings"

	"github.com/streamfusion-ai/operations/internal/deploy"
)

func JobExecution(action, phase string) (targetAction, startPhase string, reconcile bool) {
	if phase == "RECONCILING" {
		if action == "DECOMMISSION" {
			return deploy.ProjectDecommission, phase, true
		}
		return deploy.ProjectRecover, phase, true
	}
	switch action {
	case "DEPLOY":
		return deploy.ProjectApply, "ARTIFACT_DOWNLOAD", false
	case "ROLLBACK":
		return deploy.ProjectRollback, "TARGET_EXECUTION", false
	case "DECOMMISSION":
		return deploy.ProjectDecommission, "TARGET_EXECUTION", false
	default:
		return deploy.ProjectObserve, "OBSERVING", false
	}
}

type Outcome struct {
	Status, Phase, Code, Health string
	Promote, keepTargetLog      bool
}

// Decide whether the observed state may replace the running release.
func TargetOutcome(action string, spec deploy.ProjectDeployment, result deploy.ProjectDeployResult, reconcile bool) Outcome {
	if action == "VERIFY" {
		if result.Status == "SUCCEEDED" && result.ReleaseID == spec.ExpectedRelease {
			return Outcome{Status: "SUCCEEDED", Phase: "VERIFIED", Health: result.Health}
		}
		code := WorkerCode(errors.New(result.ErrorCode), "PROJECT_RELEASE_CHANGED")
		return Outcome{Status: "FAILED", Phase: "OBSERVING", Code: code, Health: result.Health}
	}
	if result.Status == "UNKNOWN" {
		return Outcome{Status: "UNKNOWN", Phase: "RECONCILING", Code: "PROJECT_RECOVERY_REQUIRED", keepTargetLog: true}
	}
	if result.Status != "SUCCEEDED" {
		code := WorkerCode(errors.New(result.ErrorCode), "PROJECT_TARGET_FAILED")
		status := "FAILED"
		if reconcile || code == "PROJECT_RELEASE_CHANGED" {
			status = "UNKNOWN"
		}
		return Outcome{Status: status, Phase: "TARGET_EXECUTION", Code: code, keepTargetLog: true}
	}
	switch {
	case action == "DECOMMISSION":
		if result.ReleaseID == "" && result.Health == "NOT_DEPLOYED" {
			return Outcome{Status: "SUCCEEDED", Phase: "DECOMMISSIONED", Health: result.Health, Promote: true, keepTargetLog: true}
		}
	case result.ReleaseID == spec.ReleaseID:
		if result.Health != "READY" {
			return Outcome{Status: "UNKNOWN", Phase: "RECONCILING", Code: "PROJECT_HEALTH_UNCONFIRMED", Health: result.Health}
		}
		return Outcome{Status: "SUCCEEDED", Phase: "VERIFIED", Health: result.Health, Promote: true, keepTargetLog: true}
	case reconcile && result.ReleaseID == spec.ExpectedRelease:
		return Outcome{Status: "FAILED", Phase: "BASELINE_RETAINED", Code: "PROJECT_CHANGE_NOT_ACTIVE", Health: result.Health, keepTargetLog: true}
	}
	return Outcome{Status: "UNKNOWN", Phase: "RECONCILING", Code: "PROJECT_RELEASE_CHANGED"}
}

var projectResultCode = regexp.MustCompile(`^[A-Z][A-Z0-9_]{1,79}$`)

func WorkerCode(err error, fallback string) string {
	if err != nil && projectResultCode.MatchString(err.Error()) {
		return err.Error()
	}
	return fallback
}

func ExecutionLine(now, phase, code string) string {
	if code != "" {
		return now + "  " + phase + "  " + code + "\n"
	}
	return now + "  " + phase + "\n"
}

func startupLog(output string) string {
	log := strings.TrimSpace(deploy.RedactSoftwareLogs(output))
	if log == "" {
		return ""
	}
	const limit = 5500
	if len(log) > limit {
		log = "[较早的日志已截断]\n" + strings.ToValidUTF8(log[len(log)-limit:], "")
	}
	return "[本次 Java 启动日志]\n" + log + "\n"
}

func TargetLog(action string, spec deploy.ProjectDeployment, result deploy.ProjectDeployResult, outcome Outcome, reconcile bool, now string) string {
	if !outcome.keepTargetLog {
		return ""
	}
	log := ""
	if !reconcile && (action == "DEPLOY" || action == "ROLLBACK") && spec.Kind == "JAVA" && result.Phase == "TARGET_EXECUTION" {
		log = startupLog(result.Output)
	}
	if result.WarningCode == "PROJECT_RELEASE_RETENTION_PENDING" {
		log += ExecutionLine(now, "RELEASE_RETENTION", result.WarningCode)
	}
	return log
}
