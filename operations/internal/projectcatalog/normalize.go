package projectcatalog

import (
	"errors"
	"path"
	"regexp"
	"strings"

	"github.com/google/uuid"
	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/projectconfig"
	"github.com/streamfusion-ai/operations/internal/validation"
)

type Invalid string

func (e Invalid) Error() string { return string(e) }

var applicationVariableName = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]{0,99}$`)
var applicationJenkinsCredentialID = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,119}$`)

func ValidJenkinsCredentialID(value string) bool {
	return applicationJenkinsCredentialID.MatchString(value)
}

func ValidText(value string, limit int) bool {
	return len(value) <= limit && !strings.ContainsRune(value, '\x00')
}
func ValidAbsolutePath(value string) bool {
	return len(value) <= 240 && strings.HasPrefix(value, "/") && value != "/" && path.Clean(value) == value && !strings.ContainsAny(value, "\\\r\n\x00")
}

func NormalizeRepository(r *Repository) error {
	r.Name, r.URL, r.Branch = strings.TrimSpace(r.Name), strings.TrimSpace(r.URL), strings.TrimSpace(r.Branch)
	r.JenkinsCredentialID = strings.TrimSpace(r.JenkinsCredentialID)
	if r.JenkinsCredentialID != "" && !ValidJenkinsCredentialID(r.JenkinsCredentialID) {
		return errors.New("Jenkins 凭据 ID 仅支持字母、数字、点、下划线和连字符")
	}
	if !validation.Name(r.Name) {
		return errors.New("请填写仓库名称，最多60个字符")
	}
	if _, err := ParseRepositoryEndpoint(r.URL); err != nil {
		return err
	}
	if !ValidText(r.Branch, 240) || strings.ContainsAny(r.Branch, "\r\n\t ") || strings.HasPrefix(r.Branch, "-") {
		return errors.New("分支、标签或提交格式不正确")
	}
	if r.GitAccountID != "" && !deploy.ID.MatchString(r.GitAccountID) {
		return errors.New("Git账号不正确")
	}
	return nil
}

func NormalizeProject(p *Project) error {
	if p.Repositories == nil {
		p.Repositories = []Repository{}
	}
	if p.Modules == nil {
		p.Modules = []Module{}
	}
	if p.Environments == nil {
		p.Environments = []Environment{}
	}
	p.Name, p.Description = strings.TrimSpace(p.Name), strings.TrimSpace(p.Description)
	p.Code = strings.TrimSpace(p.Code)
	if !validation.Name(p.Code) {
		return errors.New("请填写项目代码，最多60个字符")
	}
	if !validation.Name(p.Name) || !ValidText(p.Description, 2000) {
		return errors.New("请填写项目名称，说明最多2000字节")
	}
	if err := NormalizeJenkinsURL(&p.JenkinsURL); err != nil {
		return err
	}
	if len(p.Repositories) > 20 || len(p.Modules) > 40 || len(p.Environments) > 20 {
		return errors.New("每项目最多20个仓库、40个模块和20个环境")
	}
	ids := map[string]bool{}
	assign := func(id *string) error {
		if *id == "" {
			*id = uuid.NewString()
		}
		if !deploy.ID.MatchString(*id) || ids[*id] {
			return errors.New("配置条目标识重复或无效，请刷新后重试")
		}
		ids[*id] = true
		return nil
	}
	repositories, err := normalizeRepositories(p.Repositories, assign)
	if err != nil {
		return err
	}
	modules, err := normalizeModules(p.Modules, repositories, assign)
	if err != nil {
		return err
	}
	return normalizeEnvironments(p.Environments, p.Modules, modules, assign)
}

func normalizeRepositories(rows []Repository, assign func(*string) error) (map[string]bool, error) {
	repositories := make(map[string]bool, len(rows))
	names := map[string]bool{}
	for i := range rows {
		r := &rows[i]
		if err := assign(&r.ID); err != nil {
			return nil, err
		}
		if err := NormalizeRepository(r); err != nil {
			return nil, err
		}
		if names[strings.ToLower(r.Name)] {
			return nil, errors.New("仓库名称不能重复")
		}
		names[strings.ToLower(r.Name)] = true
		repositories[r.ID] = true
	}
	return repositories, nil
}

func normalizeModules(rows []Module, repositories map[string]bool, assign func(*string) error) (map[string]bool, error) {
	names := map[string]bool{}
	modules := make(map[string]bool, len(rows))
	for i := range rows {
		m := &rows[i]
		if m.Build.Steps == nil {
			m.Build.Steps = []Step{}
		}
		m.Name = strings.TrimSpace(m.Name)
		if err := assign(&m.ID); err != nil {
			return nil, err
		}
		if !validation.Name(m.Name) || names[strings.ToLower(m.Name)] {
			return nil, errors.New("模块名称不能为空或重复")
		}
		if err := m.Catalog.Normalize(); err != nil {
			return nil, err
		}
		names[strings.ToLower(m.Name)] = true
		if m.RepositoryID != "" && !repositories[m.RepositoryID] {
			return nil, errors.New("模块只能使用本项目的仓库")
		}
		if m.Directory == "" {
			m.Directory = "."
		}
		if m.Build.Context == "" {
			m.Build.Context = "."
		}
		if m.Build.Kind == "" {
			m.Build.Kind = "DOCKERFILE"
		}
		if m.Runtime.Kind == "" {
			m.Runtime.Kind = "DOCKER"
		}
		if m.Build.Kind != "DOCKERFILE" && m.Build.Kind != "COMMAND" && m.Build.Kind != "STATIC" || m.Runtime.Kind != "DOCKER" && m.Runtime.Kind != "NATIVE" && m.Runtime.Kind != "STATIC" {
			return nil, errors.New("请选择有效的构建和运行方式")
		}
		if !projectconfig.ValidRelativePath(m.Directory) || !projectconfig.ValidRelativePath(m.Build.Context) || !projectconfig.ValidRelativePath(m.Build.Dockerfile) {
			return nil, errors.New("模块、构建上下文和Dockerfile须使用仓库内的相对路径")
		}
		if !projectconfig.ValidRelativePath(m.Build.OutputPath) || strings.ContainsAny(m.Build.OutputPath, "*?[") {
			return nil, errors.New("产物路径须为模块目录下的固定相对路径")
		}
		if m.Build.Account != "" && (!validation.SystemAccount(m.Build.Account) || m.Build.Account == "root") {
			return nil, errors.New("构建账号须为普通系统账号")
		}
		if !ValidText(m.Build.Toolchain, 240) || !ValidText(m.Runtime.Command, 8192) || len(m.Build.Steps) > 30 {
			return nil, errors.New("工具链、启动命令或构建步骤超出限制")
		}
		for j := range m.Build.Steps {
			s := &m.Build.Steps[j]
			s.Name = strings.TrimSpace(s.Name)
			if s.Privilege == "" {
				s.Privilege = "ACCOUNT"
			}
			if s.Workdir == "" {
				s.Workdir = "."
			}
			if s.TimeoutSeconds == 0 {
				s.TimeoutSeconds = 600
			}
			if !validation.Name(s.Name) || strings.TrimSpace(s.Command) == "" || !ValidText(s.Command, 8192) || !projectconfig.ValidRelativePath(s.Workdir) || s.TimeoutSeconds < 1 || s.TimeoutSeconds > 7200 || s.Privilege != "ACCOUNT" && s.Privilege != "ROOT" {
				return nil, errors.New("请核对步骤名称、命令、相对目录、权限和超时（最多7200秒）")
			}
		}
		h := &m.Runtime.Health
		if h.Kind == "" {
			h.Kind = "NONE"
		}
		if h.Kind != "NONE" && h.Kind != "HTTP" && h.Kind != "TCP" && h.Kind != "COMMAND" || h.Port < 0 || h.Port > 65535 || h.TimeoutSeconds < 0 || h.TimeoutSeconds > 600 || !ValidText(h.Path, 240) || !ValidText(h.Command, 8192) || strings.ContainsAny(h.Path, "\r\n") {
			return nil, errors.New("健康检查配置不正确")
		}
		if h.Kind == "HTTP" && h.Path != "" && !strings.HasPrefix(h.Path, "/") {
			return nil, errors.New("HTTP健康检查路径须以 / 开头")
		}
		modules[m.ID] = true
	}
	return modules, nil
}

func normalizeEnvironments(rows []Environment, projectModules []Module, modules map[string]bool, assign func(*string) error) error {
	names := map[string]bool{}
	for i := range rows {
		e := &rows[i]
		if e.Deployments == nil {
			e.Deployments = []Deployment{}
		}
		e.Name = strings.TrimSpace(e.Name)
		if err := assign(&e.ID); err != nil {
			return err
		}
		if !validation.Name(e.Name) || names[strings.ToLower(e.Name)] || len(e.Deployments) > 40 {
			return errors.New("环境名称不能为空或重复，每环境最多40个模块配置")
		}
		names[strings.ToLower(e.Name)] = true
		ports := map[string]bool{}
		for j := range e.Deployments {
			d := &e.Deployments[j]
			if d.Ports == nil {
				d.Ports = []Port{}
			}
			if d.Variables == nil {
				d.Variables = []Variable{}
			}
			if d.Mounts == nil {
				d.Mounts = []Mount{}
			}
			if err := assign(&d.ID); err != nil {
				return err
			}
			if !modules[d.ModuleID] {
				return errors.New("每环境的模块配置必须属于本项目")
			}
			if d.RuntimePolicy != nil {
				kind := "SYSTEMD"
				for _, module := range projectModules {
					if module.ID == d.ModuleID {
						if module.Runtime.Kind == "STATIC" {
							return errors.New("静态文件的运行策略由所选Web服务管理")
						}
						if module.Runtime.Kind == "DOCKER" {
							kind = "DOCKER"
						}
					}
				}
				if err := d.RuntimePolicy.Validate(kind); err != nil {
					return errors.New("运行策略与模块运行方式不匹配")
				}
			}
			if err := NormalizeDeployment(d, modules, ports); err != nil {
				return err
			}
			mountTargets := map[string]bool{}
			for _, m := range d.Mounts {
				if !ValidAbsolutePath(m.Source) || !ValidAbsolutePath(m.Target) || mountTargets[m.Target] {
					return errors.New("挂载须使用规范的绝对目录，容器目录不能重复")
				}
				mountTargets[m.Target] = true
			}
			l := &d.Logs
			if l.Kind != "" && l.Kind != "FILE" && l.Kind != "DOCKER" && l.Kind != "JOURNAL" || l.Directory != "" && !ValidAbsolutePath(l.Directory) || !ValidText(l.Pattern, 120) || strings.ContainsAny(l.Pattern, "/\\\r\n") || l.RetentionDays < 0 || l.RetentionDays > 3650 || l.MaxMiB < 0 || l.MaxMiB > 1048576 {
				return errors.New("日志来源、目录、文件规则或保留范围不正确")
			}
		}
	}
	return nil
}
