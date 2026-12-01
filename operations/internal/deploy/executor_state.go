package deploy

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func Digest(v any) string {
	b, _ := json.Marshal(v)
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}
func stamp() string { return time.Now().UTC().Format(time.RFC3339Nano) }
func atomicJSON(filename string, v any) error {
	b, e := json.Marshal(v)
	if e != nil {
		return e
	}
	f, e := os.CreateTemp(filepath.Dir(filename), ".record-")
	if e != nil {
		return e
	}
	tmp := f.Name()
	defer os.Remove(tmp)
	if _, e = f.Write(b); e == nil {
		e = f.Sync()
	}
	if ce := f.Close(); e == nil {
		e = ce
	}
	if e != nil {
		os.Remove(tmp)
		return e
	}
	if e = os.Rename(tmp, filename); e != nil {
		return e
	}
	d, e := os.Open(filepath.Dir(filename))
	if e != nil {
		return e
	}
	defer d.Close()
	return d.Sync()
}
func readJSON(filename string, v any) error {
	b, e := os.ReadFile(filename)
	if e != nil {
		return e
	}
	if len(b) > 128<<10 {
		return errors.New("RECORD_TOO_LARGE")
	}
	return StrictJSON(b, v)
}

// InitTarget is an explicit administrator command. The host onboarding flow
// invokes the same fixed installer over SSH after the operator confirms it.

func (x *executor) recover(req Request, resultFile string, output io.Writer, reason string) error {
	if e := x.checkpoint(req, "RECOVERY"); e != nil {
		return e
	}
	res := Result{ProtocolVersion: 1, ExecutorVersion: Version, ControllerID: req.ControllerID, TargetID: req.TargetID, JobID: req.JobID, InputHash: req.InputHash, Status: "UNKNOWN", Phase: "RECOVERY_REQUIRED", ErrorCode: reason, ObservedAt: stamp()}
	if req.Baseline != nil {
		var activateError error
		previewClaimed := req.Candidate.Config.Preview != nil && x.previewClaimed(req)
		if previewClaimed {
			activateError = x.recordPreviewClaim(req)
		}
		if activateError == nil && (req.Candidate.Config.Preview == nil || previewClaimed) {
			activateError = x.activate(*req.Baseline)
		}
		if activateError == nil {
			if actual, e := x.healthy(*req.Baseline); e == nil {
				res.ReleaseID = actual.ReleaseID
				res.ImageID = actual.ImageID
				res.ContainerID = actual.ContainerID
				res.ConfigHash = actual.ConfigHash
				res.Health = actual.Health
				res.Preview = actual.Preview
				res.Status = "FAILED"
				res.Phase = "BASELINE_RESTORED"
				if req.Candidate.Config.Preview != nil && !previewClaimed {
					res.Phase = "BASELINE_UNCHANGED"
				}
			}
		}
	} else {
		name := "sfops-" + strings.ReplaceAll(req.Candidate.InstanceID, "-", "")
		out, e := x.docker("ps", "-a", "--filter", "name=^/"+name+"$", "--format", "{{.ID}}")
		if e == nil {
			if len(bytes.TrimSpace(out)) == 0 || x.stopOwned(*req.Candidate) == nil {
				res.Status = "FAILED"
				res.Phase = "EMPTY_BASELINE_RESTORED"
				res.Health = "STOPPED"
			}
		}
	}
	if e := atomicJSON(resultFile, res); e != nil {
		return e
	}
	return json.NewEncoder(output).Encode(res)
}
func (x *executor) checkpoint(req Request, phase string) error {
	if req.Plugin != nil {
		if e := x.pluginLog(req, phase, ""); e != nil {
			return e
		}
	}
	return atomicJSON(filepath.Join(x.root, "jobs", req.JobID, "progress.json"), Result{ProtocolVersion: 1, ExecutorVersion: Version, ControllerID: req.ControllerID, TargetID: req.TargetID, JobID: req.JobID, InputHash: req.InputHash, Status: "UNKNOWN", Phase: phase, ObservedAt: stamp()})
}
