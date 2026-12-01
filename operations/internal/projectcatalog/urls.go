package projectcatalog

import (
	"net"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"unicode"
)

var applicationJenkinsHostLabel = regexp.MustCompile(`^[0-9A-Za-z](?:[0-9A-Za-z-]{0,61}[0-9A-Za-z])?$`)

func NormalizeJenkinsURL(value *string) error {
	return normalizeHTTPURLWithMessage(value, "Jenkins 作业链接须为 HTTP 或 HTTPS 地址，且不能包含账号、查询参数或片段")
}

func normalizeHTTPURLWithMessage(value *string, msg string) error {
	*value = strings.TrimSpace(*value)
	if *value == "" {
		return nil
	}
	invalid := Invalid(msg)
	u, err := url.Parse(*value)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.User != nil || u.ForceQuery || u.RawQuery != "" || strings.Contains(*value, "#") || len(*value) > 2048 {
		return invalid
	}
	if strings.ContainsFunc(*value, unicode.IsSpace) || strings.ContainsFunc(u.Path, unicode.IsControl) || strings.Contains(u.Path, `\`) {
		return invalid
	}
	if port := u.Port(); port != "" {
		if n, err := strconv.Atoi(port); err != nil || n < 1 || n > 65535 {
			return invalid
		}
	} else if strings.HasSuffix(u.Host, ":") {
		return invalid
	}
	host := u.Hostname()
	ip := net.ParseIP(host)
	if strings.HasPrefix(u.Host, "[") && (ip == nil || !strings.Contains(host, ":")) {
		return invalid
	}
	if ip == nil {
		if len(host) > 253 {
			return invalid
		}
		for _, label := range strings.Split(strings.TrimSuffix(host, "."), ".") {
			if !applicationJenkinsHostLabel.MatchString(label) {
				return invalid
			}
		}
	}
	return nil
}
