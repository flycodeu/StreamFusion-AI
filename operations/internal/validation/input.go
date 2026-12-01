package validation

import (
	"regexp"
	"strings"
)

var systemAccountPattern = regexp.MustCompile(`^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$`)

func SystemAccount(value string) bool {
	return systemAccountPattern.MatchString(value)
}

func Name(n string) bool {
	return len(strings.TrimSpace(n)) > 0 && len([]rune(n)) <= 60 && !strings.ContainsAny(n, "\r\n\x00")
}
