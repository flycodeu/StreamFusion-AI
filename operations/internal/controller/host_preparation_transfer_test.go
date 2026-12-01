package controller

import (
	"testing"
	"time"
)

func TestPreparationTimeoutKeepsSlowUploadBounded(t *testing.T) {
	if preparationUploadTimeout != 2*time.Hour || preparationUploadIdleTimeout != 15*time.Minute || preparationResponseTimeout != 15*time.Minute+30*time.Second {
		t.Fatal("unexpected transfer limits or standalone maintenance allowance")
	}
	for _, tc := range []struct {
		name     string
		snapshot preparationSnapshot
		want     time.Duration
	}{
		{"install", preparationSnapshot{LauncherSHA: "launcher"}, 148 * time.Minute},
		{"update", preparationSnapshot{LauncherSHA: "launcher", UpdateFromSHA: "old"}, 148 * time.Minute},
		{"legacy repair", preparationSnapshot{}, 135 * time.Minute},
		{"authorize only", preparationSnapshot{AuthorizeOnly: true}, 15 * time.Minute},
		{"terminal only", preparationSnapshot{TerminalTools: true}, 15 * time.Minute},
	} {
		if got := preparationBudget(tc.snapshot); got != tc.want {
			t.Errorf("%s: got %s, want %s", tc.name, got, tc.want)
		}
	}
}
