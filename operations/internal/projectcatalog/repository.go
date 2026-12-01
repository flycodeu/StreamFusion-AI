package projectcatalog

import (
	"errors"
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

var scpRepository = regexp.MustCompile(`^([A-Za-z0-9_.-]+)@([A-Za-z0-9][A-Za-z0-9.-]*):([^\s]+)$`)

type RepositoryEndpoint struct {
	Host, Method, Scheme, User string
	Port                       int
}

// ParseRepositoryEndpoint validates a project repository address without making a network call.
func ParseRepositoryEndpoint(value string) (RepositoryEndpoint, error) {
	endpoint := RepositoryEndpoint{}
	if value == "" {
		return endpoint, nil
	}
	if len(value) > 2048 || strings.ContainsAny(value, "\x00\r\n\t ") {
		return endpoint, errors.New("仓库地址格式不正确")
	}
	if parts := scpRepository.FindStringSubmatch(value); parts != nil {
		if strings.HasPrefix(parts[3], "-") {
			return endpoint, errors.New("仓库地址格式不正确")
		}
		return RepositoryEndpoint{Host: strings.ToLower(parts[2]), Method: "SSH", Scheme: "scp", User: parts[1]}, nil
	}
	u, err := url.Parse(value)
	if err != nil || u.Hostname() == "" || u.Path == "" || u.Path == "/" || u.RawQuery != "" || u.Fragment != "" || strings.HasPrefix(u.Hostname(), "-") {
		return endpoint, errors.New("请填写 HTTPS 或 SSH 仓库地址")
	}
	if u.Scheme != "https" && u.Scheme != "http" && u.Scheme != "ssh" {
		return endpoint, errors.New("仓库地址只支持 HTTP、HTTPS 或 SSH")
	}
	endpoint.Host, endpoint.Scheme = strings.ToLower(u.Hostname()), u.Scheme
	if u.Port() != "" {
		port, err := strconv.Atoi(u.Port())
		if err != nil || port < 1 || port > 65535 {
			return endpoint, errors.New("仓库端口不正确")
		}
		endpoint.Port = port
	}
	if u.Scheme == "ssh" {
		if u.User != nil {
			if _, set := u.User.Password(); set {
				return endpoint, errors.New("请通过 Git 账号选择认证，不要把密码写入仓库地址")
			}
			endpoint.User = u.User.Username()
		}
		endpoint.Method = "SSH"
		return endpoint, nil
	}
	if u.User != nil {
		return endpoint, errors.New("请通过 Git 账号选择认证，不要把账号或 Token 写入仓库地址")
	}
	endpoint.Method = "HTTPS"
	if endpoint.Port == 0 {
		if u.Scheme == "https" {
			endpoint.Port = 443
		} else {
			endpoint.Port = 80
		}
	}
	return endpoint, nil
}
