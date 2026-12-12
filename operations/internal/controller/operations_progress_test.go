package controller

import (
	"testing"

	"github.com/google/uuid"
	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

func TestInstallationProgressAcceptsActualCheckpointsButNotForeignOrFinalResults(t *testing.T) {
	req := deploy.Request{ControllerID: "controller", TargetID: "host", JobID: "job", InputHash: "hash"}
	base := deploy.Result{ProtocolVersion: 1, ExecutorVersion: deploy.Version, ControllerID: req.ControllerID, TargetID: req.TargetID, JobID: req.JobID, InputHash: req.InputHash, Phase: "OFFICIAL_PACKAGES_APPLY", Status: "UNKNOWN"}
	for _, phase := range []string{"TRANSFER", "SERVICE_IMAGE_PULL", "OFFICIAL_REFRESH", "OFFICIAL_PLAN_VERIFY", "OFFICIAL_PACKAGES_APPLY", "DOCKER_PACKAGES_APPLY", "NATIVE_REDIS_BUILD", "NATIVE_START", "SERVICE_HEALTH", "MANAGEMENT_EXECUTE", "MANAGEMENT_VERIFY", "MANAGEMENT_ROLLBACK"} {
		got := base
		got.Phase = phase
		if !validJobProgress(req, got) {
			t.Errorf("lost actual checkpoint %s", phase)
		}
	}
	for _, mutate := range []func(*deploy.Result){
		func(r *deploy.Result) { r.ControllerID = "other" },
		func(r *deploy.Result) { r.TargetID = "other" },
		func(r *deploy.Result) { r.JobID = "other" },
		func(r *deploy.Result) { r.InputHash = "other" },
		func(r *deploy.Result) { r.ProtocolVersion = 2 },
		func(r *deploy.Result) { r.ExecutorVersion = "other" },
		func(r *deploy.Result) { r.Phase = "SERVICE_INSTALLED"; r.Status = "SUCCEEDED" },
		func(r *deploy.Result) { r.Phase = "untrusted text" },
	} {
		got := base
		mutate(&got)
		if validJobProgress(req, got) {
			t.Fatal("accepted unrelated or final result", got)
		}
	}
}

func TestInstallJobExposesLiveProgressAndAdvancesToImport(t *testing.T) {
	s, browser := setup(t)
	browser.login()
	d, err := serviceinstall.Find("mysql", "8.4.11")
	if err != nil {
		t.Fatal(err)
	}
	for _, definition := range serviceinstall.BuiltinCommandCatalog() {
		if definition.Key == d.Key && definition.Version == d.Version {
			d = definition
			break
		}
	}
	d, err = serviceinstall.UpgradeBuiltinCommandFlow(d)
	if err != nil {
		t.Fatal(err)
	}
	id, at := uuid.NewString(), "2026-12-11T04:00:00Z"
	phase := "INSTALL_MATERIAL_DOCKER"
	if _, err = s.DB.Exec(`INSERT INTO jobs(id,actor_id,kind,idempotency_key,request_hash,status,phase,input_json,trace_id,created_at,updated_at)
		VALUES(?,?,'SOFTWARE_INSTALL',?,?,'RUNNING',?,'{}','trace',?,?)`, id, browser.currentAdmin(), id, hashToken(id), phase, at, at); err != nil {
		t.Fatal(err)
	}
	req := deploy.Request{JobID: id, ExecutorVersion: deploy.Version, Installation: &serviceinstall.Request{
		Definition: d, Source: serviceinstall.Source{Type: "ARCHIVE", ByteSize: 200},
	}}
	result := deploy.Result{JobID: id, ProtocolVersion: 1, ExecutorVersion: deploy.Version, Phase: phase,
		InstallTransfer: &deploy.InstallTransfer{ReceivedBytes: 60, TotalBytes: 200}}
	if !validJobProgress(req, result) {
		t.Fatal("built-in archive phase was rejected")
	}
	browser.h.recordSoftwareInstallProgress(req, result, at)
	updatedAt := "2026-12-11T04:00:05Z"
	browser.h.recordSoftwareInstallProgress(req, result, updatedAt)
	job := dataOf(t, browser.call("GET", "/jobs/"+id, nil, 200))
	status := job["installTransfer"].(map[string]any)
	if job["phaseName"] != "接收并校验离线镜像" || status["receivedBytes"] != float64(60) ||
		status["totalBytes"] != float64(200) || status["lastChangeAt"] != at || status["observedAt"] != updatedAt {
		t.Fatalf("unexpected progress: %v", job)
	}
	result.InstallTransfer.ReceivedBytes = 140
	browser.h.recordSoftwareInstallProgress(req, result, updatedAt)
	job = dataOf(t, browser.call("GET", "/jobs/"+id, nil, 200))
	status = job["installTransfer"].(map[string]any)
	if status["receivedBytes"] != float64(140) || status["lastChangeAt"] != updatedAt {
		t.Fatalf("transfer did not advance: %v", status)
	}
	result.Phase, result.InstallTransfer = "SERVICE_IMAGE_LOAD", nil
	browser.h.recordSoftwareInstallProgress(req, result, updatedAt)
	if _, err = s.DB.Exec("UPDATE jobs SET phase=? WHERE id=?", result.Phase, id); err != nil {
		t.Fatal(err)
	}
	job = dataOf(t, browser.call("GET", "/jobs/"+id, nil, 200))
	if job["phase"] != result.Phase || job["installTransfer"] != nil {
		t.Fatalf("import still exposed transfer state: %v", job)
	}
}
