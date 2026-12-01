package deploy

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

func (x *executor) docker(args ...string) ([]byte, error) {
	limit := 45 * time.Second
	if len(args) > 0 && args[0] == "pull" {
		limit = 8 * time.Minute
	}
	if len(args) > 1 && args[0] == "image" && args[1] == "load" {
		limit = 2 * time.Minute
	}
	return x.dockerWithin(limit, args...)
}

func (x *executor) dockerWithin(limit time.Duration, args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	return x.dockerWithinContext(ctx, args...)
}
func (x *executor) dockerWithinContext(ctx context.Context, args ...string) ([]byte, error) {
	if x.softwareRun != nil {
		deadline, _ := ctx.Deadline()
		return x.softwareRun(time.Until(deadline), "/usr/bin/docker", args...)
	}
	if e := secureAncestors(x.owner.DockerBinary); e != nil {
		return nil, e
	}
	cmd := exec.CommandContext(ctx, x.owner.DockerBinary, append([]string{"--host", "unix://" + x.owner.DockerSocket}, args...)...)
	cmd.Env = []string{"PATH=/usr/bin:/bin", "HOME=/root", "DOCKER_CONFIG=" + filepath.Join(x.root, "docker-config")}
	out := &cappedBuffer{limit: 64 << 10}
	cmd.Stdout, cmd.Stderr = commandOutputs(ctx, out)
	logExecutedCommand(ctx, cmd.Path, cmd.Args[1:]...)
	err := cmd.Run()
	return out.Bytes(), err
}
func (x *executor) compose(r Release) (string, error) {
	if r.Config.ZLM != nil {
		return x.zlmCompose(r)
	}
	if r.Config.Preview != nil {
		return x.previewCompose(r)
	}
	dir := filepath.Join(x.root, "instances", r.InstanceID, "releases", r.ID)
	if e := os.MkdirAll(dir, 0700); e != nil {
		return "", e
	}
	name := "sfops-" + strings.ReplaceAll(r.InstanceID, "-", "")
	dataDir := filepath.Join(x.root, "instances", r.InstanceID, "data")
	if e := os.Mkdir(dataDir, 0750); e == nil {
		if e = os.Chown(dataDir, 10001, 10001); e != nil {
			return "", e
		}
	} else if !os.IsExist(e) {
		return "", e
	}
	info, e := os.Lstat(dataDir)
	if e != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return "", errors.New("INSTANCE_DATA_PATH_UNSAFE")
	}
	confHash := Digest(r.Config)
	service := map[string]any{"image": r.ImageID, "pull_policy": "never", "container_name": name, "entrypoint": []string{"java", "-jar", "/app/app.jar"}, "command": []string{}, "user": "10001:10001", "init": true, "read_only": true, "tmpfs": []string{"/tmp:rw,noexec,nosuid,size=64m"}, "cap_drop": []string{"ALL"}, "security_opt": []string{"no-new-privileges:true"}, "restart": "unless-stopped", "mem_limit": strconv.Itoa(r.Config.MemoryMiB) + "m", "cpus": 1.0, "pids_limit": 256, "environment": map[string]string{"SERVER_PORT": strconv.Itoa(r.Config.ContainerPort), "SPRING_PROFILES_ACTIVE": r.Config.Profile}, "ports": []string{fmt.Sprintf("%s:%d:%d", r.Config.BindAddress, r.Config.HostPort, r.Config.ContainerPort)}, "labels": map[string]string{"com.streamfusion.ops.controller": x.owner.ControllerID, "com.streamfusion.ops.instance": r.InstanceID, "com.streamfusion.ops.release": r.ID, "com.streamfusion.ops.config": confHash}, "logging": map[string]any{"driver": "json-file", "options": map[string]string{"max-size": "10m", "max-file": "3"}}}
	env := service["environment"].(map[string]string)
	env["SERVER_ADDRESS"] = "0.0.0.0"
	env["SF_API_WORK_DIR"] = "/var/lib/streamfusion"
	service["volumes"] = []map[string]any{{"type": "bind", "source": dataDir, "target": "/var/lib/streamfusion"}}
	for _, b := range r.Bindings {
		if b.Validate() != nil {
			return "", errors.New("BINDING_INVALID")
		}
		secret := x.secrets[b.ID]
		if b.CredentialID != "" && secret == "" {
			return "", errors.New("CREDENTIAL_UNAVAILABLE")
		}
		if b.Kind == "MYSQL" {
			env["SPRING_DATASOURCE_URL"] = fmt.Sprintf("jdbc:mysql://%s:%d/%s", b.Host, b.Port, b.Database)
			env["SPRING_DATASOURCE_USERNAME"] = b.Username
			env["SPRING_DATASOURCE_PASSWORD"] = secret
		} else {
			env["SPRING_DATA_REDIS_HOST"] = b.Host
			env["SPRING_DATA_REDIS_PORT"] = strconv.Itoa(b.Port)
			env["SPRING_DATA_REDIS_USERNAME"] = b.Username
			env["SPRING_DATA_REDIS_PASSWORD"] = secret
			if b.Database != "" {
				env["SPRING_DATA_REDIS_DATABASE"] = b.Database
			}
		}
	}
	if r.Config.InitialPasswordCredentialID != "" {
		secret := x.secrets[r.Config.InitialPasswordCredentialID+":"+r.Config.InitialPasswordRevision]
		if secret == "" {
			return "", errors.New("INITIAL_PASSWORD_UNAVAILABLE")
		}
		env["SF_AUTH_INITIAL_PASSWORD"] = secret
	}
	for k, v := range env {
		env[k] = strings.ReplaceAll(v, "$", "$$")
	}
	filename := filepath.Join(dir, "compose.json")
	if _, e := os.Stat(filename); e == nil {
		var old any
		if e = readJSON(filename, &old); e != nil {
			return "", e
		}
		b, _ := json.Marshal(map[string]any{"services": map[string]any{"app": service}})
		existing, _ := os.ReadFile(filename)
		if !bytes.Equal(existing, b) {
			return "", errors.New("RELEASE_MATERIAL_CONFLICT")
		}
		return filename, nil
	}
	if e := atomicJSON(filename, map[string]any{"services": map[string]any{"app": service}}); e != nil {
		return "", e
	}
	return filename, nil
}
func (x *executor) inspected(r Release) (Result, error) {
	out, e := x.docker("container", "inspect", "sfops-"+strings.ReplaceAll(r.InstanceID, "-", ""))
	if e != nil {
		return Result{}, errors.New("CONTAINER_NOT_RUNNING")
	}
	var rows []struct {
		ID     string
		Image  string
		Config struct{ Labels map[string]string }
		State  struct{ Running bool }
	}
	if json.Unmarshal(out, &rows) != nil || len(rows) != 1 {
		return Result{}, errors.New("INSPECT_INVALID")
	}
	v := rows[0]
	l := v.Config.Labels
	if l["com.streamfusion.ops.controller"] != x.owner.ControllerID || l["com.streamfusion.ops.instance"] != r.InstanceID {
		return Result{}, errors.New("CONTAINER_NOT_OWNED")
	}
	held, err := x.applicationHeld(r.InstanceID)
	if err != nil {
		return Result{}, err
	}
	if l["com.streamfusion.ops.release"] != r.ID || l["com.streamfusion.ops.config"] != Digest(r.Config) || v.Image != r.ImageID || v.State.Running == held {
		return Result{}, errors.New("ACTUAL_RELEASE_MISMATCH")
	}
	actual := Result{ReleaseID: r.ID, ImageID: v.Image, ConfigHash: Digest(r.Config), ContainerID: v.ID, Health: "PROCESS_RUNNING", ObservedAt: stamp()}
	if held {
		actual.Health = "STOPPED"
	}
	if _, err := os.Stat(x.applicationPolicyFile(r.InstanceID)); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		state, err := x.applicationPolicy(ctx, r, applicationContainer{ID: v.ID})
		if err != nil {
			return Result{}, err
		}
		if state.Actual == nil || state.Configured == nil || Digest(*state.Actual) != Digest(runtimePolicyEffective(*state.Configured, state.Held, "DOCKER")) {
			return Result{}, errors.New("RUNTIME_POLICY_UNCONFIRMED")
		}
		actual.RuntimePolicy = state
	}
	return actual, nil
}
func (x *executor) healthy(r Release) (Result, error) {
	if held, err := x.applicationHeld(r.InstanceID); err != nil {
		return Result{}, err
	} else if held {
		return x.inspected(r)
	}
	if r.Config.ZLM != nil {
		return x.zlmObserved(r)
	}
	if r.Config.Preview != nil {
		return x.previewHealth(r)
	}
	end := time.Now().Add(time.Duration(r.Config.HealthSeconds) * time.Second)
	client := &http.Client{Timeout: 2 * time.Second, Transport: &http.Transport{Proxy: nil}, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	defer client.CloseIdleConnections()
	for time.Now().Before(end) {
		actual, e := x.inspected(r)
		if e == nil {
			url := fmt.Sprintf("http://%s:%d%s", r.Config.BindAddress, r.Config.HostPort, r.Config.HealthPath)
			resp, e := client.Get(url)
			if e == nil {
				body, _ := io.ReadAll(io.LimitReader(resp.Body, 8193))
				resp.Body.Close()
				var health struct{ Status string }
				if resp.StatusCode == 200 && len(body) <= 8192 && json.Unmarshal(body, &health) == nil && health.Status == "UP" {
					actual.Health = "APPLICATION_READY"
					return actual, nil
				}
			}
		}
		time.Sleep(time.Second)
	}
	return Result{}, errors.New("APPLICATION_HEALTH_FAILED")
}
func (x *executor) activate(r Release) error {
	file, e := x.compose(r)
	if e != nil {
		return e
	}
	policyFile, held, e := x.applicationComposePolicy(r)
	if e != nil {
		return e
	}
	args := []string{"compose", "--project-name", "sfops-" + strings.ReplaceAll(r.InstanceID, "-", ""), "-f", file}
	if policyFile != "" {
		args = append(args, "-f", policyFile)
	}
	args = append(args, "up", "-d", "--pull", "never", "--no-build", "--force-recreate")
	if held {
		args = append(args, "--no-start")
	}
	_, e = x.docker(args...)
	if e != nil {
		return errors.New("COMPOSE_ACTIVATE_FAILED")
	}
	return nil
}
func (x *executor) stopOwned(r Release) error {
	out, e := x.docker("container", "inspect", "sfops-"+strings.ReplaceAll(r.InstanceID, "-", ""))
	if e != nil {
		return errors.New("OWNERSHIP_INSPECT_FAILED")
	}
	var rows []struct {
		Config struct{ Labels map[string]string }
	}
	if json.Unmarshal(out, &rows) != nil || len(rows) != 1 || rows[0].Config.Labels["com.streamfusion.ops.controller"] != x.owner.ControllerID || rows[0].Config.Labels["com.streamfusion.ops.instance"] != r.InstanceID {
		return errors.New("CONTAINER_NOT_OWNED")
	}
	_, e = x.docker("rm", "-f", "sfops-"+strings.ReplaceAll(r.InstanceID, "-", ""))
	return e
}
func validateRelease(r *Release) error {
	if r == nil || !ID.MatchString(r.ID) || !ID.MatchString(r.InstanceID) || !ID.MatchString(r.ArtifactID) || !Hex.MatchString(r.ArchiveSHA256) || r.ByteSize < 1 || r.ByteSize > ArchiveLimitFor(r.Config.Recipe()) || !strings.HasPrefix(r.ImageID, "sha256:") || !Hex.MatchString(strings.TrimPrefix(r.ImageID, "sha256:")) {
		return errors.New("RELEASE_INVALID")
	}
	if len(r.Bindings) > 2 {
		return errors.New("BINDING_LIMIT")
	}
	if environment := r.RuntimeEnvironment; environment != nil {
		if r.Config.Recipe() != "java-compose-v1" || !ID.MatchString(environment.InstallationID) || !ID.MatchString(environment.TargetID) || environment.PluginVersion != "21-jre" || environment.RecipeRevision != "java-runtime-v1" || !Hex.MatchString(strings.TrimPrefix(environment.ImageID, "sha256:")) || !Hex.MatchString(strings.TrimPrefix(environment.ImageDigest, "sha256:")) {
			return errors.New("RUNTIME_ENVIRONMENT_INVALID")
		}
	}
	if (r.Config.Preview != nil || r.Config.ZLM != nil) && len(r.Bindings) != 0 {
		return errors.New("PREVIEW_BINDING_FORBIDDEN")
	}
	kinds := map[string]bool{}
	for _, b := range r.Bindings {
		if b.Validate() != nil || kinds[b.Kind] {
			return errors.New("BINDING_INVALID_OR_DUPLICATE_KIND")
		}
		kinds[b.Kind] = true
	}
	return r.Config.Validate()
}

func (x *executor) checkImageTag(tag, imageID string) error {
	out, err := x.docker("image", "inspect", "--format", "{{.Id}}", tag)
	if err == nil {
		if strings.TrimSpace(string(out)) != imageID {
			return errors.New("IMAGE_TAG_COLLISION")
		}
		return nil
	}
	if strings.Contains(string(out), "No such image") || strings.Contains(string(out), "No such object") {
		return nil
	}
	return errors.New("IMAGE_TAG_INSPECT_FAILED")
}
