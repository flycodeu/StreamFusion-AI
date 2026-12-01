package controller

import (
	"context"
	"net/http"
	"os/exec"
	"runtime"
	"strings"

	"github.com/streamfusion-ai/operations/internal/hosts"
)

// This probe reads Linux procfs and the root filesystem only. It neither uses
// sudo nor interpolates host input. Both samples share one SSH session.
const hostMetricsCommand = "/bin/sh -s"

var hostMetricsScript = controllerScript("observe/host-metrics.sh")

func localHostMetrics(ctx context.Context) *hosts.MetricsSnapshot {
	if runtime.GOOS != "linux" {
		return &hosts.MetricsSnapshot{Code: "PLATFORM_UNSUPPORTED", ObservedAt: Now(), OS: runtime.GOOS, CPUCores: runtime.NumCPU()}
	}
	out, errOut := &limitedOutput{limit: hosts.MetricsOutputLimit + 1}, &limitedOutput{limit: 1024}
	cmd := exec.CommandContext(ctx, "/bin/sh", "-s")
	cmd.Stdin = strings.NewReader(hostMetricsScript)
	cmd.Stdout, cmd.Stderr = out, errOut
	if cmd.Run() != nil {
		return &hosts.MetricsSnapshot{Code: "PROBE_FAILED", ObservedAt: Now()}
	}
	m, e := hosts.ParseMetrics(Now(), out.String())
	if e != nil {
		return &hosts.MetricsSnapshot{Code: "RESPONSE_INVALID", ObservedAt: Now()}
	}
	return m
}

// GET is deliberately side-effect free. Collection is owned by the coordinator.
func (h *HTTP) readHostMetrics(w http.ResponseWriter, r *http.Request, id string) {
	t, e := h.store.readTarget(id)
	if e != nil {
		h.opsError(w, r, e)
		return
	}
	o, e := h.store.readHostObservation(t)
	if e != nil {
		h.internal(w, r, e)
		return
	}
	h.success(w, r, o)
}
func (h *HTTP) probeHostMetrics(ctx context.Context, t target) *hosts.MetricsSnapshot {
	if t.Kind == "LOCAL" {
		return localHostMetrics(ctx)
	}
	m := &hosts.MetricsSnapshot{ObservedAt: Now()}
	client, closeClient, e := h.store.connectSSH(ctx, t)
	if e != nil {
		m.Code, _ = hostSSHError(e)
		return m
	}
	defer closeClient()
	out, errOut := &limitedOutput{limit: hosts.MetricsOutputLimit + 1}, &limitedOutput{limit: 1024}
	if runSSHCommand(client, hostMetricsCommand, strings.NewReader(hostMetricsScript), out, errOut) != nil {
		m.Code = "PROBE_FAILED"
		return m
	}
	parsed, e := hosts.ParseMetrics(Now(), out.String())
	if e != nil {
		m.Code = "RESPONSE_INVALID"
		return m
	}
	return parsed
}
