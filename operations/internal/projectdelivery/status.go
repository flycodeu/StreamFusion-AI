package projectdelivery

import (
	"database/sql"
	"errors"
	"time"
)

type rowReader interface {
	QueryRow(query string, args ...any) *sql.Row
}

// RegistrationReadError distinguishes a registration read from a broken release record.
type RegistrationReadError struct {
	Err error
}

func (e *RegistrationReadError) Error() string { return e.Err.Error() }
func (e *RegistrationReadError) Unwrap() error { return e.Err }

type Job struct {
	JobID       string `json:"jobId"`
	Action      string `json:"action"`
	Status      string `json:"status"`
	Phase       string `json:"phase"`
	ErrorCode   string `json:"errorCode,omitempty"`
	Health      string `json:"health,omitempty"`
	ObservedAt  string `json:"observedAt"`
	TraceID     string `json:"traceId"`
	BuildNumber int    `json:"buildNumber,omitempty"`
	Commit      string `json:"commit,omitempty"`
	ReleaseID   string `json:"releaseId,omitempty"`
}

type Version struct {
	ReleaseID      string `json:"releaseId"`
	BuildNumber    int    `json:"buildNumber"`
	Commit         string `json:"commit"`
	ObservedAt     string `json:"observedAt"`
	Kind           string `json:"kind"`
	TargetID       string `json:"targetId"`
	HostName       string `json:"hostName"`
	Address        string `json:"address,omitempty"`
	Port           int    `json:"port"`
	ServerName     string `json:"serverName,omitempty"`
	SiteHealthPath string `json:"siteHealthPath,omitempty"`
}

const jobSummaryFields = `id,action,status,phase,error_code,health,updated_at,trace_id,build_number,commit_id,release_id`
const ObservationValidity = 5 * time.Minute

func scanJob(row *sql.Row) (job Job, err error) {
	err = row.Scan(&job.JobID, &job.Action, &job.Status, &job.Phase, &job.ErrorCode, &job.Health,
		&job.ObservedAt, &job.TraceID, &job.BuildNumber, &job.Commit, &job.ReleaseID)
	return
}

func ReadJob(q rowReader, id string) (Job, error) {
	return scanJob(q.QueryRow("SELECT "+jobSummaryFields+" FROM project_deployment_jobs WHERE id=?", id))
}

func NextQueuedJob(q rowReader) (Job, error) {
	return scanJob(q.QueryRow("SELECT " + jobSummaryFields + ` FROM project_deployment_jobs
        WHERE status='QUEUED' AND (action='VERIFY' OR EXISTS (SELECT 1 FROM targets t
            WHERE t.id=project_deployment_jobs.target_id AND t.maintenance=0))
        ORDER BY updated_at,id LIMIT 1`))
}

func readVersion(q rowReader, id string) (*Version, error) {
	if id == "" {
		return nil, nil
	}
	var v Version
	err := q.QueryRow(`SELECT id,build_number,commit_id,updated_at,coalesce(target_id,''),host_name,
		coalesce(json_extract(snapshot_json,'$.spec.kind'),''),coalesce(json_extract(snapshot_json,'$.spec.address'),''),
		coalesce(json_extract(snapshot_json,'$.spec.port'),0),coalesce(json_extract(snapshot_json,'$.spec.site.serverName'),''),
		coalesce(json_extract(snapshot_json,'$.spec.site.healthPath'),'')
		FROM project_deployment_jobs WHERE id=? AND action='DEPLOY' AND status='SUCCEEDED'`, id).
		Scan(&v.ReleaseID, &v.BuildNumber, &v.Commit, &v.ObservedAt, &v.TargetID, &v.HostName, &v.Kind, &v.Address, &v.Port, &v.ServerName, &v.SiteHealthPath)
	return &v, err
}

func ReadVersions(q rowReader, id string) (current, previous string, err error) {
	err = q.QueryRow(`SELECT current_id,coalesce(previous_id,'') FROM project_deployment_running WHERE deployment_id=?`, id).Scan(&current, &previous)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return
}

// ReadStatus validates the deployment's project before reading jobs and releases.
func ReadStatus(q rowReader, projectID, id string) (map[string]any, error) {
	kind, err := readKind(q, projectID, id)
	if err != nil {
		return nil, &RegistrationReadError{Err: err}
	}
	data := map[string]any{"health": "NOT_DEPLOYED"}
	if kind != "" {
		data["kind"] = kind
	}
	current, previous, err := ReadVersions(q, id)
	if err == nil && current != "" {
		data["health"] = "UNKNOWN"
		data["current"], err = readVersion(q, current)
	}
	if previous != "" && err == nil {
		data["previous"], err = readVersion(q, previous)
	}
	if err == nil {
		err = readActivity(q, id, current, data)
	}
	return data, err
}

// Status polling needs the kind and the release records for one registration,
// not the full project configuration used when planning changes.
func readKind(q rowReader, projectID, id string) (string, error) {
	var moduleKind, deployMode, managedInstanceID string
	err := q.QueryRow(`SELECT coalesce(json_extract(m.config_json,'$.catalog.kind'),''),
		coalesce(json_extract(d.config_json,'$.deployMode'),''),
		coalesce(json_extract(d.config_json,'$.managedInstanceId'),'')
		FROM application_deployments d
		JOIN application_modules m ON m.project_id=d.project_id AND m.id=d.module_id
		WHERE d.project_id=? AND d.id=?`, projectID, id).Scan(&moduleKind, &deployMode, &managedInstanceID)
	if err != nil {
		return "", err
	}
	return Kind(moduleKind, deployMode, managedInstanceID), nil
}

func readActivity(q rowReader, id, current string, data map[string]any) error {
	read := func(field, conditions string, args ...any) (Job, error) {
		job, err := scanJob(q.QueryRow("SELECT "+jobSummaryFields+` FROM project_deployment_jobs
			WHERE deployment_id=? `+conditions, append([]any{id}, args...)...))
		if err == nil {
			data[field] = job
		} else if errors.Is(err, sql.ErrNoRows) {
			err = nil
		}
		return job, err
	}
	if _, err := read("latest", "ORDER BY created_at DESC,id DESC LIMIT 1"); err != nil {
		return err
	}
	pending, err := read("pending", "AND action<>'VERIFY' AND status IN ('QUEUED','RUNNING','UNKNOWN')")
	if err != nil {
		return err
	}
	check, err := read("lastCheck", `AND action='VERIFY' AND baseline_id=? AND status IN ('SUCCEEDED','FAILED')
		ORDER BY updated_at DESC,id DESC LIMIT 1`, current)
	if err != nil {
		return err
	}
	if _, err = read("activeCheck", "AND action='VERIFY' AND status IN ('QUEUED','RUNNING')"); err != nil {
		return err
	}
	if pending.JobID != "" {
		data["health"] = "UNKNOWN"
	}
	if current == "" {
		delete(data, "lastCheck")
		if pending.JobID != "" && check.JobID != "" && check.ReleaseID == pending.ReleaseID {
			data["lastCheck"] = check
			data["healthObservedAt"] = check.ObservedAt
		}
		return nil
	}
	var health, observed string
	err = q.QueryRow(`SELECT health,updated_at FROM project_deployment_jobs WHERE deployment_id=?
		AND release_id=? AND action IN ('DEPLOY','ROLLBACK') AND status='SUCCEEDED'
		ORDER BY updated_at DESC,id DESC LIMIT 1`, id, current).Scan(&health, &observed)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if check.JobID != "" && check.ObservedAt >= observed {
		health, observed = check.Health, check.ObservedAt
		if check.Status == "FAILED" {
			health = "UNKNOWN"
		}
	} else {
		delete(data, "lastCheck")
	}
	if observed != "" {
		data["healthObservedAt"] = observed
	}
	if pending.JobID == "" && (health == "READY" || health == "UNHEALTHY") {
		t, parseErr := time.Parse(time.RFC3339Nano, observed)
		if parseErr != nil || time.Since(t) > ObservationValidity {
			health = "STALE"
		}
		data["health"] = health
	}
	return nil
}

func Kind(moduleKind, deployMode, managedInstanceID string) string {
	if managedInstanceID != "" {
		return ""
	}
	switch {
	case deployMode == "NATIVE" && moduleKind == "BACKEND":
		return "JAVA"
	case deployMode == "STATIC" && moduleKind == "FRONTEND":
		return "STATIC"
	}
	return ""
}
