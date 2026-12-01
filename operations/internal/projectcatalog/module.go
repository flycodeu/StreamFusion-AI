package projectcatalog

import (
	"path"
	"strings"

	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/projectconfig"
)

type ModuleCatalog struct {
	Kind              string                         `json:"kind"`
	Description       string                         `json:"description,omitempty"`
	Environment       string                         `json:"environment"`
	Dependencies      []string                       `json:"dependencies,omitempty"`
	StartCommand      string                         `json:"startCommand"`
	RuntimeMode       string                         `json:"runtimeMode"`
	AccessURL         string                         `json:"accessUrl,omitempty"`
	CheckCommand      string                         `json:"checkCommand,omitempty"`
	TestCommand       string                         `json:"testCommand,omitempty"`
	SkipTests         bool                           `json:"skipTests,omitempty"`
	BuildCommand      string                         `json:"buildCommand,omitempty"`
	ArtifactPath      string                         `json:"artifactPath,omitempty"`
	DefaultPort       int                            `json:"defaultPort,omitempty"`
	HealthPath        string                         `json:"healthPath,omitempty"`
	Profiles          []string                       `json:"profiles,omitempty"`
	DefaultProfile    string                         `json:"defaultProfile,omitempty"`
	EnvHints          []projectconfig.EnvHint        `json:"envHints,omitempty"`
	ProxyHints        []projectconfig.ProxyHint      `json:"proxyHints,omitempty"`
	ConfigTemplates   []projectconfig.ConfigTemplate `json:"configTemplates,omitempty"`
	SupportsContainer bool                           `json:"supportsContainer,omitempty"`
}

func applicationArtifactPathValid(value string) bool {
	if value == "" {
		return true
	}
	if len(value) > 240 || strings.HasPrefix(value, "/") || strings.ContainsAny(value, "\\\r\n\t\x00:?") || strings.Contains(value, "..") {
		return false
	}
	cleaned := path.Clean(value)
	return cleaned != ".." && !strings.HasPrefix(cleaned, "../")
}

func (c *ModuleCatalog) Normalize() error {
	if c == nil {
		return nil
	}
	c.Kind, c.RuntimeMode = strings.TrimSpace(c.Kind), strings.TrimSpace(c.RuntimeMode)
	c.Description = strings.TrimSpace(c.Description)
	c.Environment, c.StartCommand = strings.TrimSpace(c.Environment), strings.TrimSpace(c.StartCommand)
	c.CheckCommand = strings.TrimSpace(c.CheckCommand)
	c.TestCommand = strings.TrimSpace(c.TestCommand)
	c.BuildCommand = strings.TrimSpace(c.BuildCommand)
	c.ArtifactPath = strings.TrimSpace(c.ArtifactPath)
	c.HealthPath = strings.TrimSpace(c.HealthPath)
	c.DefaultProfile = strings.TrimSpace(c.DefaultProfile)
	for _, value := range []string{c.Kind, c.RuntimeMode} {
		if !ValidText(value, 240) || strings.ContainsAny(value, "\r\n") {
			return Invalid("模块类型和运行方式最多240字节，请各填一行")
		}
	}
	if !ValidText(c.Description, 500) {
		return Invalid("模块描述最多500字节")
	}
	if !ValidText(c.Environment, 2000) || !ValidText(c.StartCommand, 8192) {
		return Invalid("运行环境最多2000字节，启动命令最多8192字节")
	}
	for _, cmd := range []string{c.CheckCommand, c.TestCommand, c.BuildCommand} {
		if !ValidText(cmd, 4096) || projectconfig.ContainsSecret(cmd) {
			return Invalid("检查、测试或构建命令最多4096字节，请勿包含明文凭据")
		}
	}
	if !applicationArtifactPathValid(c.ArtifactPath) {
		return Invalid("产物路径须为模块目录下的有效相对路径")
	}
	if c.DefaultPort < 0 || c.DefaultPort > 65535 {
		return Invalid("模块默认端口须在 1–65535 之间")
	}
	if c.HealthPath != "" && (!strings.HasPrefix(c.HealthPath, "/") || len(c.HealthPath) > 240 || strings.ContainsAny(c.HealthPath, "\r\n\x00")) {
		return Invalid("健康检查路径须以 / 开头且不超过240字节")
	}
	if c.DefaultProfile != "" && !projectconfig.ValidProfile(c.DefaultProfile) {
		return Invalid("默认 Profile 格式不正确")
	}
	if projectconfig.ContainsSecret(c.Description) || projectconfig.ContainsSecret(c.Environment) || projectconfig.ContainsSecret(c.StartCommand) {
		return Invalid("请通过环境变量引用凭据，避免在模块说明或命令中填写明文凭据")
	}
	if len(c.Dependencies) > 0 {
		seen := make(map[string]bool, len(c.Dependencies))
		cleaned := make([]string, 0, len(c.Dependencies))
		for _, dep := range c.Dependencies {
			dep = strings.TrimSpace(dep)
			if dep == "" {
				continue
			}
			if !ValidText(dep, 64) || strings.ContainsAny(dep, "\r\n") || projectconfig.ContainsSecret(dep) {
				return Invalid("每个依赖软件最多64字节，且不能包含换行或明文凭据")
			}
			key := strings.ToLower(dep)
			if seen[key] {
				continue
			}
			seen[key] = true
			cleaned = append(cleaned, dep)
			if len(cleaned) > 20 {
				return Invalid("单个模块最多登记20项依赖软件")
			}
		}
		c.Dependencies = cleaned
	}
	if len(c.Profiles) > 0 {
		seen := make(map[string]bool, len(c.Profiles))
		cleaned := make([]string, 0, len(c.Profiles))
		for _, profile := range c.Profiles {
			profile = strings.TrimSpace(profile)
			if profile == "" {
				continue
			}
			if !projectconfig.ValidProfile(profile) {
				return Invalid("环境 Profile 名称格式不正确")
			}
			key := strings.ToLower(profile)
			if seen[key] {
				continue
			}
			seen[key] = true
			cleaned = append(cleaned, profile)
			if len(cleaned) > 20 {
				return Invalid("单个模块最多登记20个 Profile")
			}
		}
		c.Profiles = cleaned
	}
	if len(c.EnvHints) > 0 {
		seen := make(map[string]bool, len(c.EnvHints))
		cleaned := make([]projectconfig.EnvHint, 0, len(c.EnvHints))
		for _, hint := range c.EnvHints {
			hint.Name = strings.TrimSpace(hint.Name)
			hint.Profile = strings.TrimSpace(hint.Profile)
			if hint.Name == "" {
				continue
			}
			if !applicationVariableName.MatchString(hint.Name) || (hint.Profile != "" && !projectconfig.ValidProfile(hint.Profile)) {
				return Invalid("环境变量提示名称或 Profile 格式不正确")
			}
			if seen[hint.Name] {
				continue
			}
			seen[hint.Name] = true
			hint.Sensitive = hint.Sensitive || projectconfig.IsSensitiveName(hint.Name)
			if hint.Sensitive {
				hint.DefaultValue = ""
			} else if !ValidText(hint.DefaultValue, 512) || strings.ContainsAny(hint.DefaultValue, "\r\n") || projectconfig.ContainsSecret(hint.DefaultValue) {
				return Invalid("环境变量提示默认值过长或包含疑似凭据")
			}
			cleaned = append(cleaned, hint)
			if len(cleaned) > 40 {
				return Invalid("单个模块最多保留40项环境变量提示")
			}
		}
		c.EnvHints = cleaned
	}
	if len(c.ProxyHints) > 0 {
		cleaned := make([]projectconfig.ProxyHint, 0, len(c.ProxyHints))
		for _, hint := range c.ProxyHints {
			hint.Location = strings.TrimSpace(hint.Location)
			if hint.Location == "" {
				continue
			}
			if !strings.HasPrefix(hint.Location, "/") || len(hint.Location) > 120 || strings.ContainsAny(hint.Location, " \t\r\n\x00") || hint.TargetPort < 0 || hint.TargetPort > 65535 {
				return Invalid("识别的代理路径或端口提示格式不正确")
			}
			cleaned = append(cleaned, hint)
			if len(cleaned) > 15 {
				return Invalid("单个模块最多保留15条代理路径提示")
			}
		}
		c.ProxyHints = cleaned
	}
	if len(c.ConfigTemplates) > 0 {
		seen := make(map[string]bool, len(c.ConfigTemplates))
		cleaned := make([]projectconfig.ConfigTemplate, 0, len(c.ConfigTemplates))
		for _, tpl := range c.ConfigTemplates {
			tpl.Filename = strings.TrimSpace(tpl.Filename)
			tpl.Profile = strings.TrimSpace(tpl.Profile)
			tpl.Format = strings.TrimSpace(strings.ToLower(tpl.Format))
			if tpl.Filename == "" {
				continue
			}
			if !deploy.ValidAppConfigFilename(tpl.Filename) || seen[tpl.Filename] ||
				(tpl.Profile != "" && !projectconfig.ValidProfile(tpl.Profile)) ||
				len(tpl.Content) > 32<<10 || strings.ContainsRune(tpl.Content, '\x00') {
				return Invalid("模块配置模板文件名或内容超出限制")
			}
			seen[tpl.Filename] = true
			tpl.Content = deploy.NormalizeConfigText(tpl.Content)
			cleaned = append(cleaned, tpl)
			if len(cleaned) >= 8 {
				break
			}
		}
		c.ConfigTemplates = cleaned
	}
	if strings.TrimSpace(c.AccessURL) != "" {
		access := c.AccessURL
		if err := normalizeHTTPURLWithMessage(&access, "模块访问地址须为 HTTP 或 HTTPS 地址，且不能包含账号、查询参数或片段"); err != nil {
			return err
		}
		c.AccessURL = access
	} else {
		c.AccessURL = ""
	}
	return nil
}
