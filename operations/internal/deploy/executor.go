package deploy

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

type cappedBuffer struct {
	bytes.Buffer
	limit int
}

func (b *cappedBuffer) Write(p []byte) (int, error) {
	n := len(p)
	remaining := b.limit - b.Len()
	if remaining > 0 {
		keep := n
		if keep > remaining {
			keep = remaining
		}
		b.Buffer.Write(p[:keep])
	}
	return n, nil
}

type executor struct {
	serviceLogMu      sync.Mutex
	root              string
	owner             Owner
	secrets           map[string]string
	softwareRun       func(time.Duration, string, ...string) ([]byte, error)
	installationInput io.Reader
}

// Execute reads a bounded JSON envelope followed by the declared archive.
// Lost replies never imply a safe retry: intent and pending survive process exit.
func Execute(input io.Reader, output io.Writer) error {
	if runtime.GOOS != "linux" || runtime.GOARCH != "amd64" || os.Geteuid() != 0 {
		return errors.New("LINUX_EXECUTOR_REQUIRED")
	}
	bin, e := os.Executable()
	if e != nil {
		return e
	}
	root := filepath.Dir(bin)
	if !ValidRoot(root) || filepath.Base(bin) != "executor" {
		return errors.New("EXECUTOR_INSTALL_REQUIRED")
	}
	if e = secureAncestors(bin); e != nil {
		return e
	}
	x := executor{root: root}
	if e = readJSON(filepath.Join(root, "owner.json"), &x.owner); e != nil {
		return e
	}
	req, br, e := ReadExecutorRequest(input)
	if e != nil {
		return e
	}
	x.secrets = req.Secrets
	req.Secrets = nil
	x.installationInput = br
	if req.ProtocolVersion != 1 || req.ExecutorVersion != Version || req.ControllerID != x.owner.ControllerID || req.TargetID != x.owner.TargetID || x.owner.ExecutorVersion != Version {
		return errors.New("EXECUTOR_IDENTITY_MISMATCH")
	}
	if req.Action == "CAPABILITIES" {
		// A successful protected invocation proves mutation authority separately
		// from optional Docker/Compose availability. This action changes no state.
		capabilities := inspectExecutorCapabilities(x.owner, runtime.GOOS+"/"+runtime.GOARCH, x.dockerWithin)
		capabilities["commandRecipeVersion"] = CommandRecipeVersion
		capabilities["configurationFileVersion"] = ConfigurationFileVersion
		capabilities["projectDeployVersion"] = ProjectDeployVersion
		capabilities["commandTrustFingerprint"] = x.commandTrustFingerprint()
		return json.NewEncoder(output).Encode(capabilities)
	}
	if req.ProjectDeployment != nil || strings.HasPrefix(req.Action, "PROJECT_DEPLOY_") {
		return x.executeProjectDeployment(req, output)
	}
	if req.MavenConfig != nil || req.Action == MavenConfigReadAction || req.Action == MavenConfigWriteAction {
		return x.executeMavenConfig(req, output)
	}
	if req.AppConfig != nil || strings.HasPrefix(req.Action, "APP_CONFIG_") {
		return x.executeAppConfig(req, output)
	}
	if req.Management != nil {
		return x.executeSoftware(req, output)
	}
	if req.GitAccount != nil || req.Action == "GIT_ACCOUNT_CONFIGURE" || req.Action == "GIT_ACCOUNT_REMOVE" {
		return x.executeGitAccount(req, output)
	}
	if req.GitKey != nil || req.Action == "GIT_KEY_PREPARE" || req.Action == "GIT_KEY_READ" || req.Action == "GIT_HOST_KEY_CHECK" {
		return x.executeGitKey(req, output)
	}
	if req.Firewall != nil || strings.HasPrefix(req.Action, "FIREWALL_") {
		return x.executeFirewall(req, output)
	}
	if req.GitRepository != nil || strings.HasPrefix(req.Action, "GIT_REPOSITORY_") || req.NodeEnvironment != nil || strings.HasPrefix(req.Action, "NODE_ENVIRONMENT_") || req.Software != nil || req.Installation != nil || strings.HasPrefix(req.Action, "SOFTWARE_") {
		return x.executeSoftware(req, output)
	}
	if applicationLifecycleAction(req.ApplicationOperation) || applicationLifecycleAction(req.Action) {
		return x.executeApplicationLifecycle(req, output)
	}
	if req.Action == "TOOL_PROBE" {
		return x.toolProbe(output)
	}
	if req.Action == "PROBE" {
		osRelease, e := os.ReadFile("/etc/os-release")
		distroID, _ := parseOSRelease(osRelease)
		if runtime.GOOS != "linux" || runtime.GOARCH != "amd64" || e != nil || distroID == "" {
			return errors.New("TARGET_PLATFORM_UNSUPPORTED")
		}
		v, e := x.docker("version", "--format", "{{.Server.Version}}")
		if e != nil {
			return errors.New("DOCKER_UNAVAILABLE")
		}
		c, e := x.docker("compose", "version", "--short")
		if e != nil {
			return errors.New("COMPOSE_UNAVAILABLE")
		}
		pendingJob := ""
		storageRoot, free, err := x.dockerStorage()
		if err != nil {
			return err
		}
		var pending Request
		if readJSON(filepath.Join(root, "pending.json"), &pending) == nil {
			pendingJob = pending.JobID
		} else if _, e := os.Lstat(filepath.Join(root, "pending.json")); !os.IsNotExist(e) {
			return errors.New("TARGET_PENDING_DAMAGED")
		}
		return json.NewEncoder(output).Encode(map[string]any{"owner": x.owner, "dockerVersion": strings.TrimSpace(string(v)), "composeVersion": strings.TrimSpace(string(c)), "platform": "linux/amd64", "pendingJobId": pendingJob, "dockerRootDir": storageRoot, "dockerAvailableBytes": free, "pluginCatalogHash": pluginCatalogHash(), "previewRecipe": PreviewRecipe, "zlmRecipe": ZLMRecipe, "javaJarRecipe": "java-jar-v1"})
	}
	if req.Action == "JAVA_RUNTIME_EXPORT" {
		return x.exportRuntime(req, output)
	}
	if req.Action == "BINDING_PROBE" {
		if req.Binding == nil || req.Binding.Validate() != nil {
			return errors.New("BINDING_INVALID")
		}
		value, err := x.bindingProbe(req)
		if err != nil {
			return err
		}
		return json.NewEncoder(output).Encode(value)
	}
	if req.Action == "PREVIEW_REGISTRATION" {
		if validateRelease(req.Candidate) != nil || req.Candidate.Config.Preview == nil {
			return errors.New("PREVIEW_RELEASE_REQUIRED")
		}
		if _, e = x.inspected(*req.Candidate); e != nil {
			return e
		}
		value, err := x.previewRegistration(*req.Candidate)
		if err != nil {
			return err
		}
		return json.NewEncoder(output).Encode(value)
	}
	if req.Action == "PREVIEW_HANDOFF" {
		if validateRelease(req.Candidate) != nil || req.Candidate.Config.Preview == nil {
			return errors.New("PREVIEW_RELEASE_REQUIRED")
		}
		lock, err := x.handoffLock()
		if err != nil {
			return err
		}
		defer lock.Close()
		if _, e = x.inspected(*req.Candidate); e != nil {
			return e
		}
		value, err := x.previewHandoff(*req.Candidate)
		if err != nil {
			return err
		}
		return json.NewEncoder(output).Encode(value)
	}
	if req.Action == "ZLM_HANDOFF" {
		if validateRelease(req.Candidate) != nil || req.Candidate.Config.ZLM == nil {
			return errors.New("ZLM_RELEASE_REQUIRED")
		}
		lock, err := x.handoffLock()
		if err != nil {
			return err
		}
		defer lock.Close()
		actual, err := x.zlmObserved(*req.Candidate)
		if err != nil {
			return err
		}
		return json.NewEncoder(output).Encode(actual)
	}
	if req.Action == "INSPECT" || req.Action == "LOGS" {
		if e = validateRelease(req.Candidate); e != nil {
			return e
		}
		actual, e := x.inspected(*req.Candidate)
		if e != nil {
			return e
		}
		if req.Action == "INSPECT" {
			if req.Candidate.Config.ZLM != nil {
				actual, e = x.zlmObserved(*req.Candidate)
				if e != nil {
					return e
				}
			} else if req.Candidate.Config.Preview != nil {
				actual, e = x.previewObserved(*req.Candidate)
				if e != nil {
					return e
				}
			}
			return json.NewEncoder(output).Encode(actual)
		}
		out, e := x.docker("logs", "--timestamps", "--tail", "200", actual.ContainerID)
		if e != nil {
			return errors.New("LOG_READ_FAILED")
		}
		text := string(out)
		for _, secret := range x.secrets {
			if secret != "" {
				text = strings.ReplaceAll(text, secret, "[REDACTED]")
			}
		}
		if len(text) > 24000 {
			text = text[len(text)-24000:]
		}
		return json.NewEncoder(output).Encode(map[string]any{"text": text, "limited": true})
	}
	if req.Action == "PROGRESS" {
		if !ID.MatchString(req.JobID) || !Hex.MatchString(req.InputHash) {
			return errors.New("JOB_ID_INVALID")
		}
		var progress Result
		if e = readJSON(filepath.Join(root, "jobs", req.JobID, "progress.json"), &progress); e != nil {
			return e
		}
		if progress.JobID != req.JobID || progress.InputHash != req.InputHash {
			return errors.New("PROGRESS_IDENTITY_MISMATCH")
		}
		return json.NewEncoder(output).Encode(progress)
	}
	if req.Action == "PLUGIN_VERIFY" {
		def, err := requestPluginDefinition(req)
		if err != nil {
			return err
		}
		if !ID.MatchString(req.PluginInstallationID) {
			return errors.New("PLUGIN_ID_INVALID")
		}
		result, err := x.probePlugin(def)
		if err != nil {
			result.Status, result.ErrorCode = "FAILED", err.Error()
		}
		return json.NewEncoder(output).Encode(result)
	}
	if req.Action == "PLUGIN_LOGS" {
		text, err := x.pluginLogs(req)
		if err != nil {
			return err
		}
		return json.NewEncoder(output).Encode(map[string]any{"text": text, "limited": true})
	}
	if req.Action == "PLUGIN_INSTALL" || req.Action == "PLUGIN_REMOVE" || (req.Plugin != nil && (req.Action == "STATUS" || req.Action == "ACK")) {
		return x.executePlugin(req, output)
	}
	if !ID.MatchString(req.JobID) || !Hex.MatchString(req.InputHash) {
		return errors.New("JOB_IDENTITY_INVALID")
	}
	lock, e := targetLock(root)
	if e != nil {
		return e
	}
	defer lock.Close()
	dir := filepath.Join(root, "jobs", req.JobID)
	resultFile := filepath.Join(dir, "result.json")
	pendingFile := filepath.Join(root, "pending.json")
	var intent Request
	if req.Action == "STATUS" || req.Action == "ACK" || req.Action == "RECOVER" {
		if e = readJSON(filepath.Join(dir, "intent.json"), &intent); e != nil {
			if os.IsNotExist(e) && (req.Action == "STATUS" || req.Action == "RECOVER") {
				if _, pe := os.Lstat(pendingFile); os.IsNotExist(pe) {
					return x.recordNotStarted(req, dir, output)
				}
			}
			var pending Request
			if readJSON(pendingFile, &pending) != nil || pending.JobID != req.JobID || pending.InputHash != req.InputHash {
				return errors.New("TARGET_INTENT_MISMATCH")
			}
			intent = pending
		}
		if intent.InputHash != req.InputHash {
			return errors.New("TARGET_INTENT_MISMATCH")
		}
		var res Result
		if e = readJSON(resultFile, &res); e != nil {
			if e = readJSON(filepath.Join(dir, "progress.json"), &res); e != nil {
				res = Result{ProtocolVersion: 1, ExecutorVersion: Version, ControllerID: req.ControllerID, TargetID: req.TargetID, JobID: req.JobID, InputHash: req.InputHash, Status: "UNKNOWN", Phase: "INTENT_RECORDED", ObservedAt: stamp()}
			}
		}
		if req.Action == "STATUS" {
			if res.Status == "SUCCEEDED" {
				if _, e = x.healthy(*intent.Candidate); e != nil {
					res.Status = "UNKNOWN"
					res.ErrorCode = "ACTUAL_STATE_DRIFT"
				}
			}
			if res.Status == "FAILED" && intent.Baseline != nil {
				if _, e = x.healthy(*intent.Baseline); e != nil {
					res.Status = "UNKNOWN"
					res.ErrorCode = "RECOVERY_STATE_DRIFT"
				}
			}
			if res.Status == "FAILED" && intent.Baseline == nil && x.verifyStopped(*intent.Candidate) != nil {
				res.Status = "UNKNOWN"
				res.ErrorCode = "RECOVERY_STATE_DRIFT"
			}
			return json.NewEncoder(output).Encode(res)
		}
		if req.Action == "ACK" {
			if res.Status != "SUCCEEDED" && res.Status != "FAILED" {
				return errors.New("RESULT_NOT_FINAL")
			}
			if Digest(res) != req.ResultHash {
				return errors.New("ACK_RESULT_MISMATCH")
			}
			var ack struct{ ResultHash string }
			if readJSON(filepath.Join(dir, "ack.json"), &ack) == nil {
				if ack.ResultHash != req.ResultHash {
					return errors.New("ACK_CONFLICT")
				}
				var pending Request
				if readJSON(pendingFile, &pending) == nil && pending.JobID == req.JobID && pending.InputHash == req.InputHash {
					if e = os.Remove(pendingFile); e != nil {
						return e
					}
				}
				res.Ack = true
				return json.NewEncoder(output).Encode(res)
			}
			var pending Request
			if readJSON(pendingFile, &pending) != nil || pending.JobID != req.JobID || pending.InputHash != req.InputHash {
				return errors.New("PENDING_IDENTITY_MISMATCH")
			}
			if res.Status == "SUCCEEDED" {
				_, e = x.healthy(*intent.Candidate)
			} else if intent.Baseline != nil {
				_, e = x.healthy(*intent.Baseline)
			} else {
				e = x.verifyStopped(*intent.Candidate)
			}
			if e != nil {
				return errors.New("ACK_ACTUAL_STATE_DRIFT")
			}
			if intent.Baseline != nil && intent.Candidate.Config.Preview != nil {
				current := *intent.Candidate
				if res.Status == "FAILED" {
					current = *intent.Baseline
				}
				if e = x.previewMaintain(intent, "FINISH", current); e != nil {
					return e
				}
			}
			if e = atomicJSON(filepath.Join(dir, "ack.json"), map[string]string{"ResultHash": req.ResultHash}); e != nil {
				return e
			}
			if e = os.Remove(pendingFile); e != nil {
				return e
			}
			parent, e := os.Open(root)
			if e != nil {
				return e
			}
			e = parent.Sync()
			parent.Close()
			if e != nil {
				return e
			}
			res.Ack = true
			return json.NewEncoder(output).Encode(res)
		}
		var pending Request
		if readJSON(pendingFile, &pending) != nil || pending.JobID != req.JobID || pending.InputHash != req.InputHash {
			return errors.New("RECOVERY_PENDING_MISMATCH")
		}
		return x.recover(intent, resultFile, output, "RECOVERY_REQUESTED")
	}
	if req.Action != "ACTIVATE" {
		return errors.New("ACTION_NOT_ALLOWED")
	}
	if e = validateRelease(req.Candidate); e != nil {
		return e
	}
	if req.Baseline != nil {
		if e = validateRelease(req.Baseline); e != nil {
			return e
		}
		if req.Baseline.InstanceID != req.Candidate.InstanceID || req.Baseline.Config.DataCompatibility != req.Candidate.Config.DataCompatibility {
			return errors.New("RECOVERY_COMPATIBILITY_MISMATCH")
		}
	}
	if e = ValidatePreviewTransition(req.Candidate, req.Baseline, req.MaintenancePermit); e != nil {
		return e
	}
	frozen := req
	frozen.InputHash = ""
	frozen.Secrets = nil
	frozen.Action = "ACTIVATE"
	if Digest(frozen) != req.InputHash {
		return errors.New("INPUT_HASH_MISMATCH")
	}
	if readJSON(filepath.Join(dir, "intent.json"), &intent) == nil {
		if intent.InputHash != req.InputHash {
			return errors.New("IDEMPOTENCY_CONFLICT")
		}
		var res Result
		if e = readJSON(resultFile, &res); e != nil {
			return errors.New("UNKNOWN_RECONCILE_REQUIRED")
		}
		return json.NewEncoder(output).Encode(res)
	}
	if _, e = os.Lstat(pendingFile); !os.IsNotExist(e) {
		return errors.New("TARGET_PENDING")
	}
	deadline, e := time.Parse(time.RFC3339, req.DeadlineAt)
	if e != nil || time.Now().After(deadline) {
		return errors.New("DEADLINE_EXCEEDED")
	}
	if req.Baseline != nil {
		if _, e = x.healthy(*req.Baseline); e != nil {
			return errors.New("BASELINE_NOT_HEALTHY")
		}
	} else {
		name := "sfops-" + strings.ReplaceAll(req.Candidate.InstanceID, "-", "")
		if out, e := x.docker("ps", "-a", "--filter", "name=^/"+name+"$", "--format", "{{.ID}}"); e != nil || len(bytes.TrimSpace(out)) > 0 {
			return errors.New("EXISTING_CONTAINER_CONFLICT")
		}
		if req.Candidate.Config.ZLM != nil {
			if e = zlmPorts(req.Candidate.Config); e != nil {
				return e
			}
		} else if req.Candidate.Config.Preview != nil {
			if e = previewPorts(req.Candidate.Config); e != nil {
				return e
			}
		} else {
			listener, e := net.Listen("tcp", net.JoinHostPort(req.Candidate.Config.BindAddress, strconv.Itoa(req.Candidate.Config.HostPort)))
			if e != nil {
				return errors.New("PORT_IN_USE")
			}
			listener.Close()
		}
	}
	if _, e = x.docker("compose", "version", "--short"); e != nil {
		return errors.New("COMPOSE_UNAVAILABLE")
	}
	if e = os.Mkdir(dir, 0700); e != nil {
		return e
	}
	if e = atomicJSON(pendingFile, req); e != nil {
		return e
	}
	if e = atomicJSON(filepath.Join(dir, "intent.json"), req); e != nil {
		return e
	}
	if e = x.checkpoint(req, "TRANSFER"); e != nil {
		return e
	}
	pkg := filepath.Join(root, "packages", req.Candidate.ArchiveSHA256+".tar")
	if _, e = os.Stat(pkg); os.IsNotExist(e) {
		partial := pkg + ".partial"
		dst, e := os.OpenFile(partial, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
		if e != nil {
			return e
		}
		_, e = io.CopyN(dst, br, req.Candidate.ByteSize)
		if e == nil {
			e = dst.Sync()
		}
		dst.Close()
		if e != nil {
			return e
		}
		image, e := ValidateRecipeArchive(partial, req.Candidate.ArchiveSHA256, req.Candidate.ByteSize, req.Candidate.Config.Recipe())
		if e != nil || image != req.Candidate.ImageID {
			return errors.New("TARGET_ARCHIVE_INVALID")
		}
		if e = os.Rename(partial, pkg); e != nil {
			return e
		}
	} else {
		image, e := ValidateRecipeArchive(pkg, req.Candidate.ArchiveSHA256, req.Candidate.ByteSize, req.Candidate.Config.Recipe())
		if e != nil || image != req.Candidate.ImageID {
			return errors.New("TARGET_CACHE_INVALID")
		}
	}
	if e = x.checkpoint(req, "IMPORT"); e != nil {
		return e
	}
	tag, e := archiveTag(pkg)
	if e != nil {
		return x.recover(req, resultFile, output, "ARCHIVE_MANIFEST_INVALID")
	}
	if e = x.checkImageTag(tag, req.Candidate.ImageID); e != nil {
		return x.recover(req, resultFile, output, e.Error())
	}
	if _, e = x.docker("image", "load", "-i", pkg); e != nil {
		return x.recover(req, resultFile, output, "IMAGE_LOAD_FAILED")
	}
	if req.Baseline != nil && req.Candidate.Config.Preview != nil {
		if e = x.previewMaintain(req, "CLAIM", *req.Baseline); e != nil {
			return x.recover(req, resultFile, output, e.Error())
		}
	}
	if e = x.checkpoint(req, "ACTIVATE"); e != nil {
		return e
	}
	if e = x.prepareApplicationDeploymentPolicy(req); e != nil {
		return x.recover(req, resultFile, output, e.Error())
	}
	if e = x.activate(*req.Candidate); e == nil {
		if e = x.checkpoint(req, "HEALTH"); e != nil {
			return e
		}
		var actual Result
		actual, e = x.healthy(*req.Candidate)
		if e == nil && req.Baseline != nil && req.Candidate.Config.Preview != nil && (actual.Preview == nil || actual.Preview.State != "MAINTENANCE") {
			e = errors.New("PREVIEW_FENCE_NOT_PRESERVED")
		}
		if e == nil {
			actual.ProtocolVersion = 1
			actual.ExecutorVersion = Version
			actual.ControllerID = req.ControllerID
			actual.TargetID = req.TargetID
			actual.JobID = req.JobID
			actual.InputHash = req.InputHash
			actual.Status = "SUCCEEDED"
			actual.Phase = "HEALTH_VERIFIED"
			if e = atomicJSON(resultFile, actual); e != nil {
				return e
			}
			return json.NewEncoder(output).Encode(actual)
		}
	}
	return x.recover(req, resultFile, output, e.Error())
}
