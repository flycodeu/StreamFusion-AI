package projectdelivery

import (
	"context"
	"database/sql"
	"errors"

	"github.com/streamfusion-ai/operations/internal/deploy"
)

// ApplyOutcome writes the job outcome and its release-pointer changes in the caller's transaction.
func ApplyOutcome(tx *sql.Tx, job Job, spec deploy.ProjectDeployment, outcome Outcome, log, now string) error {
	if outcome.Promote {
		active, _, err := ReadVersions(tx, spec.ID)
		if err != nil {
			return err
		}
		if active != spec.ExpectedRelease {
			return errors.New("PROJECT_RELEASE_CHANGED")
		}
		if job.Action == "DECOMMISSION" {
			_, err = tx.Exec("DELETE FROM project_deployment_running WHERE deployment_id=? AND current_id=?", spec.ID, active)
		} else {
			_, err = tx.Exec(`INSERT INTO project_deployment_running(deployment_id,current_id,previous_id)
				VALUES(?,?,nullif(?,'')) ON CONFLICT(deployment_id) DO UPDATE SET current_id=excluded.current_id,previous_id=excluded.previous_id`,
				spec.ID, spec.ReleaseID, active)
		}
		if err != nil {
			return err
		}
	}
	result, err := tx.Exec(`UPDATE project_deployment_jobs SET status=?,phase=?,error_code=?,health=?,updated_at=?,
		execution_log=substr(execution_log||?,-8192) WHERE id=? AND status IN ('RUNNING','QUEUED')`,
		outcome.Status, outcome.Phase, outcome.Code, outcome.Health, now, ExecutionLine(now, outcome.Phase, outcome.Code)+log, job.JobID)
	if err != nil {
		return err
	}
	if n, err := result.RowsAffected(); err != nil {
		return err
	} else if n != 1 {
		return errors.New("PROJECT_JOB_CHANGED")
	}
	return nil
}

func RecoverInterruptedJobs(ctx context.Context, db *sql.DB, now string) error {
	_, err := db.ExecContext(ctx, `UPDATE project_deployment_jobs
		SET status=CASE WHEN action='VERIFY' OR phase='ARTIFACT_DOWNLOAD' THEN 'FAILED' ELSE 'UNKNOWN' END,
			error_code='PROJECT_JOB_INTERRUPTED', health='', updated_at=?,execution_log=substr(execution_log||?,-8192)
		WHERE status='RUNNING'`, now, ExecutionLine(now, "INTERRUPTED", "PROJECT_JOB_INTERRUPTED"))
	return err
}

func StartPhase(db *sql.DB, id, phase, now string) error {
	res, err := db.Exec(`UPDATE project_deployment_jobs SET status='RUNNING',phase=?,error_code='',
		updated_at=?,execution_log=substr(execution_log||?,-8192) WHERE id=? AND status IN ('QUEUED','RUNNING')`,
		phase, now, ExecutionLine(now, phase, ""), id)
	if err == nil {
		var count int64
		count, err = res.RowsAffected()
		if err == nil && count != 1 {
			err = errors.New("PROJECT_JOB_CHANGED")
		}
	}
	return err
}
