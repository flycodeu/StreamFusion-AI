package installplan

import (
	"database/sql"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

var (
	ErrStaleDraft      = errors.New("INSTALL_PLAN_STALE")
	ErrReceiptConflict = errors.New("IDEMPOTENCY_CONFLICT")
)

type rowReader interface {
	QueryRow(string, ...any) *sql.Row
}

type Draft struct {
	Plan         Plan
	id, snapshot string
	expiresAt    time.Time
}

const draftQuery = "SELECT snapshot_json,status,expires_at FROM software_install_plans WHERE id=? AND actor_id=?"

func ReadDraft(q rowReader, id, actorID string) (Draft, error) {
	var raw, status, expiry string
	if err := q.QueryRow(draftQuery, id, actorID).Scan(&raw, &status, &expiry); err != nil {
		return Draft{}, err
	}
	plan, err := DecodeSnapshot(raw)
	expires, parseErr := time.Parse(time.RFC3339, plan.ExpiresAt)
	if err != nil || parseErr != nil || status != "DRAFT" || expiry != plan.ExpiresAt ||
		time.Now().After(expires) || plan.Request().Validate() != nil {
		return Draft{}, ErrStaleDraft
	}
	return Draft{Plan: plan, id: id, snapshot: raw, expiresAt: expires}, nil
}

// Verify must use the transaction that will enqueue the job.
func (d Draft) Verify(tx *sql.Tx, actorID string) error {
	var raw, status, expiry string
	if err := tx.QueryRow(draftQuery, d.id, actorID).Scan(&raw, &status, &expiry); err != nil {
		return err
	}
	if raw != d.snapshot || status != "DRAFT" || expiry != d.Plan.ExpiresAt || time.Now().After(d.expiresAt) {
		return ErrStaleDraft
	}
	return nil
}

type Receipt struct {
	JobID              string `json:"jobId"`
	SoftwareInstanceID string `json:"softwareInstanceId"`
}

func ReadReceipt(q rowReader, actorID, key, hash string) (Receipt, error) {
	var id, priorHash, input string
	err := q.QueryRow("SELECT id,request_hash,input_json FROM jobs WHERE actor_id=? AND kind='SOFTWARE_INSTALL' AND idempotency_key=?", actorID, key).Scan(&id, &priorHash, &input)
	if err != nil {
		return Receipt{}, err
	}
	if priorHash != hash {
		return Receipt{}, ErrReceiptConflict
	}
	var req deploy.Request
	if deploy.StrictJSON([]byte(input), &req) != nil || req.Installation == nil {
		return Receipt{}, errors.New("INPUT_DAMAGED")
	}
	return Receipt{JobID: id, SoftwareInstanceID: req.Installation.SoftwareID}, nil
}

type Submission struct {
	ActorID, PlanID, Key, RequestHash        string
	ControllerID, TraceID, JobID, AcceptedAt string
	TargetLocked                             bool
}

// Enqueue persists the job, its locks, and the pending software instance together.
func Enqueue(tx *sql.Tx, p Plan, submission Submission) (Receipt, error) {
	job, now := submission.JobID, submission.AcceptedAt
	req := deploy.Request{
		ProtocolVersion: 1, ExecutorVersion: deploy.Version,
		ControllerID: submission.ControllerID, TargetID: p.TargetID,
		JobID: job, TraceID: submission.TraceID,
		Action: "SOFTWARE_INSTALL", SoftwareOperation: "SOFTWARE_INSTALL", Installation: p.Request(),
		DeadlineAt: time.Now().UTC().Add(30 * time.Minute).Format(time.RFC3339),
	}
	req.InputHash = deploy.Digest(req)
	requestJSON, err := json.Marshal(req)
	if err != nil {
		return Receipt{}, err
	}
	installJSON, err := json.Marshal(req.Installation)
	if err != nil {
		return Receipt{}, err
	}
	_, err = tx.Exec("INSERT INTO jobs(id,actor_id,kind,target_id,software_plan_id,idempotency_key,request_hash,status,phase,input_json,trace_id,created_at,updated_at) VALUES(?,?,'SOFTWARE_INSTALL',?,?,?,?,'QUEUED','PREFLIGHT',?,?,?,?)", job, submission.ActorID, p.TargetID, submission.PlanID, submission.Key, submission.RequestHash, string(requestJSON), req.TraceID, now, now)
	if err == nil {
		_, err = tx.Exec("INSERT INTO operation_locks VALUES(?,?)", "software:"+p.SoftwareID, job)
	}
	if err == nil && !submission.TargetLocked {
		// Preserve the head of the host's queue. The worker takes the same
		// lock for subsequent installs only after the preceding ACK.
		_, err = tx.Exec("INSERT INTO operation_locks SELECT ?,? WHERE NOT EXISTS(SELECT 1 FROM jobs WHERE target_id=? AND status='QUEUED' AND kind='SOFTWARE_INSTALL' AND id<>?)", "target:"+p.TargetID, job, p.TargetID, job)
	}
	if err == nil {
		_, err = tx.Exec("INSERT INTO software_instances(id,name,host_id,software_type,software_version,runtime_kind,locator,management_mode,desired_state,actual_state,binding_revision,last_job_id,data_ownership,install_plan_id,installation_json,installation_status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,'OBSERVE',?,'UNKNOWN',1,?,'OPS',?,?,'INSTALLING',?,?)", p.SoftwareID, p.Config.Name, p.TargetID, strings.ToUpper(p.Definition.Key), p.Definition.Version, RuntimeKind(p.Definition, p.Config), "pending:"+p.SoftwareID, desiredState(p.Definition), job, submission.PlanID, string(installJSON), now, now)
	}
	if err == nil && p.Node != nil {
		_, err = tx.Exec("UPDATE software_instances SET node_environment_id=? WHERE id=?", p.Node.EnvironmentID, p.SoftwareID)
		if err == nil {
			_, err = tx.Exec("UPDATE node_environments SET last_job_id=?,updated_at=? WHERE id=?", job, now, p.Node.EnvironmentID)
		}
	}
	if err == nil {
		_, err = tx.Exec("UPDATE software_install_plans SET status='SUBMITTED' WHERE id=?", submission.PlanID)
	}
	if err != nil {
		return Receipt{}, err
	}
	return Receipt{JobID: job, SoftwareInstanceID: p.SoftwareID}, nil
}

func RuntimeKind(d serviceinstall.Definition, c serviceinstall.Config) string {
	if d.Kind == "TOOL" {
		return "TOOL"
	}
	if c.Mode() == "NATIVE" {
		return "SYSTEMD"
	}
	return "DOCKER"
}

func desiredState(d serviceinstall.Definition) string {
	if d.Kind == "TOOL" {
		return "INSTALLED"
	}
	return "RUNNING"
}
