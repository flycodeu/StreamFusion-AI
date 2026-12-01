package hostprep

import (
	"context"
	"errors"
	"io"
	"net"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

type Transfer struct {
	SentBytes  int64  `json:"sentBytes"`
	TotalBytes int64  `json:"totalBytes"`
	StartedAt  string `json:"startedAt"`
	UpdatedAt  string `json:"updatedAt"`
}

type TransferReader struct {
	io.Reader
	value    Transfer
	last     time.Time
	report   func(Transfer)
	activity func()
}

func NewTransferReader(reader io.Reader, total int64, startedAt string, report func(Transfer)) *TransferReader {
	p := &TransferReader{Reader: reader, value: Transfer{TotalBytes: total, StartedAt: startedAt}, report: report}
	p.publish(true)
	return p
}

func (p *TransferReader) OnActivity(activity func()) {
	p.activity = activity
}

func (p *TransferReader) Flush() {
	p.publish(true)
}

func (p *TransferReader) Read(buf []byte) (int, error) {
	n, err := p.Reader.Read(buf)
	p.value.SentBytes += int64(n)
	if n > 0 && p.activity != nil {
		p.activity()
	}
	p.publish(false)
	return n, err
}

// The upload includes the SSH command's exit status after the last local
// read. Stop both time limits before reusing this connection for installation.
type UploadWatchdog struct {
	mu       sync.Mutex
	timer    *time.Timer
	last     time.Time
	deadline time.Time
	idle     time.Duration
	stopped  bool
	code     string
}

func NewUploadWatchdog(idle, total time.Duration, interrupt func()) *UploadWatchdog {
	now := time.Now()
	w := &UploadWatchdog{last: now, deadline: now.Add(total), idle: idle}
	w.mu.Lock()
	w.timer = time.AfterFunc(min(idle, total), func() {
		w.mu.Lock()
		defer w.mu.Unlock()
		if w.stopped {
			return
		}
		now := time.Now()
		if !now.Before(w.deadline) {
			w.code = "PREPARATION_UPLOAD_TIMEOUT"
		} else if remaining := w.last.Add(w.idle).Sub(now); remaining > 0 {
			w.timer.Reset(min(remaining, w.deadline.Sub(now)))
			return
		} else {
			w.code = "PREPARATION_UPLOAD_STALLED"
		}
		interrupt()
	})
	w.mu.Unlock()
	return w
}

func (w *UploadWatchdog) Touch() {
	w.mu.Lock()
	defer w.mu.Unlock()
	if !w.stopped && w.code == "" {
		w.last = time.Now()
	}
}

func (w *UploadWatchdog) Stop() string {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.stopped = true
	w.timer.Stop()
	if w.code == "" && !time.Now().Before(w.deadline) {
		w.code = "PREPARATION_UPLOAD_TIMEOUT"
	}
	return w.code
}

func (p *TransferReader) publish(force bool) {
	now := time.Now()
	if !force && now.Sub(p.last) < time.Second {
		return
	}
	p.last = now
	p.value.UpdatedAt = now.UTC().Format(time.RFC3339Nano)
	p.report(p.value)
}

func UploadFailure(ctx context.Context, err error, stderr string) string {
	var network net.Error
	if errors.Is(ctx.Err(), context.DeadlineExceeded) || errors.As(err, &network) && network.Timeout() {
		return "PREPARATION_UPLOAD_TIMEOUT"
	}
	if errors.Is(ctx.Err(), context.Canceled) {
		return "PREPARATION_UPLOAD_INTERRUPTED"
	}
	var exit *ssh.ExitError
	if errors.As(err, &exit) {
		diagnostic := strings.ToLower(stderr)
		if strings.Contains(diagnostic, "no space left on device") || strings.Contains(diagnostic, "disk quota exceeded") {
			return "PREPARATION_UPLOAD_NO_SPACE"
		}
		if strings.Contains(diagnostic, "permission denied") || strings.Contains(diagnostic, "read-only file system") {
			return "PREPARATION_UPLOAD_DENIED"
		}
	}
	var missing *ssh.ExitMissingError
	if errors.As(err, &network) || errors.As(err, &missing) || errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) {
		return "PREPARATION_UPLOAD_INTERRUPTED"
	}
	return "PREPARATION_UPLOAD_FAILED"
}
