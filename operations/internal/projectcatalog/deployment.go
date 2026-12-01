package projectcatalog

import (
	"fmt"
	"net"
	"regexp"
	"strings"
	"unicode/utf8"

	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/projectconfig"
)

var (
	nginxSitePattern       = regexp.MustCompile(`^[a-zA-Z0-9._-]{0,64}$`)
	nginxServerNamePattern = regexp.MustCompile(`^(_|[a-zA-Z0-9*][a-zA-Z0-9*.-]{0,120})$`)
	nginxLocationPattern   = regexp.MustCompile(`^/[a-zA-Z0-9_./-]{0,120}$`)
)

func NormalizeDeployment(d *Deployment, modules map[string]bool, envPorts map[string]bool) error {
	d.ComputedAccessURL = ""
	if d.Ports == nil {
		d.Ports = []Port{}
	}
	if d.Variables == nil {
		d.Variables = []Variable{}
	}
	if d.Mounts == nil {
		d.Mounts = []Mount{}
	}
	d.DeployMode = strings.TrimSpace(d.DeployMode)
	d.Profile = strings.TrimSpace(d.Profile)
	d.BindAddress = strings.TrimSpace(d.BindAddress)
	d.StartCommand = strings.TrimSpace(d.StartCommand)
	d.HealthPath = strings.TrimSpace(d.HealthPath)
	d.ConfigDir = strings.TrimSpace(d.ConfigDir)
	if err := normalizeProjectConfigDrafts(d.ConfigDrafts); err != nil {
		return err
	}
	if d.ConfigDir != "" && !ValidAbsolutePath(d.ConfigDir) {
		return Invalid("应用配置目录须使用规范的绝对路径")
	}
	if len(d.ConfigFiles) > 20 {
		return Invalid("单个部署配置最多关联20个配置文件")
	}
	if len(d.ConfigFiles) > 0 {
		seenFiles := make(map[string]bool, len(d.ConfigFiles))
		cleaned := make([]ConfigFileMeta, 0, len(d.ConfigFiles))
		for _, cf := range d.ConfigFiles {
			cf.Filename = strings.TrimSpace(cf.Filename)
			cf.RemotePath = strings.TrimSpace(cf.RemotePath)
			cf.Revision = strings.TrimSpace(cf.Revision)
			if cf.Filename == "" {
				continue
			}
			if !deploy.ValidAppConfigFilename(cf.Filename) || seenFiles[cf.Filename] {
				return Invalid("配置文件名称无效或存在重复")
			}
			seenFiles[cf.Filename] = true
			if cf.RemotePath != "" && !ValidAbsolutePath(cf.RemotePath) {
				return Invalid("服务器配置文件路径无效")
			}
			if cf.Revision != "" && cf.Revision != "ABSENT" && !deploy.Hex.MatchString(cf.Revision) {
				return Invalid("配置文件版本摘要无效")
			}
			var cleanCreds []string
			for _, cname := range cf.CredentialNames {
				cname = strings.TrimSpace(cname)
				if cname != "" && len(cname) <= 120 {
					cleanCreds = append(cleanCreds, cname)
				}
			}
			cf.CredentialNames = cleanCreds
			cleaned = append(cleaned, cf)
		}
		d.ConfigFiles = cleaned
	}
	if err := NormalizeRecordedVersion(&d.RecordedVersion); err != nil {
		return err
	}
	if d.DeployMode != "" && d.DeployMode != "NATIVE" && d.DeployMode != "DOCKER" && d.DeployMode != "STATIC" {
		return Invalid("部署形态仅支持 NATIVE、DOCKER 或 STATIC")
	}
	if d.Profile != "" && !projectconfig.ValidProfile(d.Profile) {
		return Invalid("运行 Profile 格式不正确")
	}
	if !ValidText(d.StartCommand, 8192) || projectconfig.ContainsSecret(d.StartCommand) {
		return Invalid("启动命令最多8192字节，且不能包含明文凭据，请使用环境变量")
	}
	if d.HealthPath != "" && (!strings.HasPrefix(d.HealthPath, "/") || len(d.HealthPath) > 240 || strings.ContainsAny(d.HealthPath, "\r\n\x00")) {
		return Invalid("健康检查路径须以 / 开头且不超过240字节")
	}
	if d.HostID != "" && !deploy.ID.MatchString(d.HostID) || d.BindAddress != "" && net.ParseIP(d.BindAddress) == nil || d.ServicePort < 0 || d.ServicePort > 65535 || d.MemoryMiB < 0 || d.MemoryMiB > 1048576 || len(d.Ports) > 30 || len(d.Variables) > 100 || len(d.Mounts) > 30 {
		return Invalid("部署主机、监听地址、端口、内存或配置数量不正确")
	}
	for k := range d.Ports {
		port := &d.Ports[k]
		if port.Protocol == "" {
			port.Protocol = "TCP"
		}
		port.Protocol = strings.ToUpper(port.Protocol)
		if port.HostPort < 1 || port.HostPort > 65535 || port.ContainerPort < 1 || port.ContainerPort > 65535 || port.Protocol != "TCP" && port.Protocol != "UDP" {
			return Invalid("请填写有效端口和TCP/UDP协议")
		}
		if d.HostID != "" && envPorts != nil {
			key := fmt.Sprintf("%s:%s:%d", d.HostID, port.Protocol, port.HostPort)
			if envPorts[key] {
				return Invalid("同一环境主机的端口配置重复")
			}
			envPorts[key] = true
		}
	}
	variables := map[string]bool{}
	for _, v := range d.Variables {
		if !applicationVariableName.MatchString(v.Name) || variables[v.Name] || !ValidText(v.Value, 4096) {
			return Invalid("环境变量名称重复、格式错误或值过长")
		}
		variables[v.Name] = true
		if (v.CredentialID == "") != (v.CredentialRevision == "") || v.CredentialID != "" && (!deploy.ID.MatchString(v.CredentialID) || v.Value != "") {
			return Invalid("变量请填写普通值或选择凭据，不能同时填写")
		}
		if v.CredentialID == "" && v.Value != "" && (projectconfig.IsSensitiveName(v.Name) || projectconfig.ContainsSecret(v.Value)) {
			return Invalid("密码、Token等敏感变量请使用凭据引用")
		}
	}
	if len(d.DependencyIDs) > 0 {
		seen := make(map[string]bool, len(d.DependencyIDs))
		cleaned := make([]string, 0, len(d.DependencyIDs))
		for _, id := range d.DependencyIDs {
			id = strings.TrimSpace(id)
			if id == "" {
				continue
			}
			if !deploy.ID.MatchString(id) {
				return Invalid("关联软件依赖标识无效")
			}
			if seen[id] {
				continue
			}
			seen[id] = true
			cleaned = append(cleaned, id)
			if len(cleaned) > 20 {
				return Invalid("单个部署配置最多关联20个软件实例")
			}
		}
		d.DependencyIDs = cleaned
	}
	if d.Nginx != nil {
		n := d.Nginx
		n.NginxSoftwareID = strings.TrimSpace(n.NginxSoftwareID)
		n.SiteName = strings.TrimSpace(n.SiteName)
		n.ServerName = strings.TrimSpace(n.ServerName)
		n.StaticDir = strings.TrimSpace(n.StaticDir)
		if n.NginxSoftwareID != "" && !deploy.ID.MatchString(n.NginxSoftwareID) {
			return Invalid("所选 Nginx 实例标识无效")
		}
		if !nginxSitePattern.MatchString(n.SiteName) {
			return Invalid("Nginx 站点名称仅支持字母、数字、点、下划线和连字符，最多64字符")
		}
		if n.ServerName != "" && !nginxServerNamePattern.MatchString(n.ServerName) {
			return Invalid("Nginx 域名格式无效")
		}
		if n.ListenPort < 0 || n.ListenPort > 65535 {
			return Invalid("Nginx 监听端口须在 1–65535 之间")
		}
		if n.StaticDir != "" && !ValidAbsolutePath(n.StaticDir) {
			return Invalid("Nginx 静态目录须使用规范的绝对路径")
		}
		if len(n.ProxyRules) > 15 {
			return Invalid("单个前端站点最多配置15条反向代理规则")
		}
		for idx := range n.ProxyRules {
			rule := &n.ProxyRules[idx]
			rule.Location = strings.TrimSpace(rule.Location)
			rule.TargetModuleID = strings.TrimSpace(rule.TargetModuleID)
			rule.UpstreamURL = strings.TrimSpace(rule.UpstreamURL)
			if !nginxLocationPattern.MatchString(rule.Location) {
				return Invalid("反向代理路径须以 / 开头，仅含字母、数字及 /._-")
			}
			if rule.TargetModuleID == "" && rule.UpstreamURL == "" {
				return Invalid("每条反向代理规则须选择目标后端模块或填写上游地址")
			}
			if rule.TargetModuleID != "" {
				if !deploy.ID.MatchString(rule.TargetModuleID) || (modules != nil && !modules[rule.TargetModuleID]) || rule.TargetModuleID == d.ModuleID {
					return Invalid("反向代理目标模块须属于本项目且不能指向自身")
				}
			}
			if rule.UpstreamURL != "" {
				if err := normalizeHTTPURLWithMessage(&rule.UpstreamURL, "反向代理上游地址须为有效的 HTTP 或 HTTPS 地址"); err != nil {
					return err
				}
			}
		}
		if n.NginxSoftwareID == "" && n.SiteName == "" && n.ServerName == "" && n.ListenPort == 0 && !n.SPA && n.StaticDir == "" && len(n.ProxyRules) == 0 {
			d.Nginx = nil
		}
	}
	return nil
}

func NormalizeRecordedVersion(version *string) error {
	*version = strings.TrimSpace(*version)
	if utf8.RuneCountInString(*version) > 100 || strings.ContainsAny(*version, "\r\n\t\x00") || projectconfig.ContainsSecret(*version) {
		return Invalid("登记版本须为单行文本，最多100个字符，请勿填写凭据")
	}
	return nil
}

func normalizeProjectConfigDrafts(drafts []deploy.ProjectConfigFile) error {
	seen := map[string]bool{}
	total := 0
	for _, file := range drafts {
		total += len(file.Content)
		if len(drafts) > 12 || total > 40<<10 {
			return Invalid("Java 配置草稿最多 12 个文件，合计不超过 40 KiB")
		}
		if seen[file.Filename] || deploy.ValidateProjectConfigFile(file) != nil || projectconfig.ContainsSecret(file.Content) {
			return Invalid("草稿仅支持不重名的 YAML 或 properties，请使用变量或凭据引用，并检查文件格式")
		}
		seen[file.Filename] = true
	}
	return nil
}
