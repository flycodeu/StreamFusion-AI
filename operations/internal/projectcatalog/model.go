package projectcatalog

import (
	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/runtimepolicy"
)

type Project struct {
	ID           string        `json:"id"`
	Code         string        `json:"code"`
	Name         string        `json:"name"`
	Description  string        `json:"description"`
	JenkinsURL   string        `json:"jenkinsUrl,omitempty"`
	Version      string        `json:"version"`
	Archived     bool          `json:"archived"`
	CreatedAt    string        `json:"createdAt"`
	UpdatedAt    string        `json:"updatedAt"`
	Repositories []Repository  `json:"repositories"`
	Modules      []Module      `json:"modules"`
	Environments []Environment `json:"environments"`
}
type Repository struct {
	ID                  string `json:"id"`
	Name                string `json:"name"`
	URL                 string `json:"url"`
	GitAccountID        string `json:"gitAccountId"`
	Branch              string `json:"branch"`
	JenkinsCredentialID string `json:"jenkinsCredentialId,omitempty"`
}
type Module struct {
	ID           string         `json:"id"`
	Name         string         `json:"name"`
	RepositoryID string         `json:"repositoryId"`
	Directory    string         `json:"directory"`
	Build        Build          `json:"build"`
	Runtime      Runtime        `json:"runtime"`
	Catalog      *ModuleCatalog `json:"catalog,omitempty"`
}
type Build struct {
	Kind       string `json:"kind"`
	HostID     string `json:"hostId"`
	Account    string `json:"account"`
	SoftwareID string `json:"softwareId"`
	Context    string `json:"context"`
	Dockerfile string `json:"dockerfile"`
	OutputPath string `json:"outputPath"`
	Toolchain  string `json:"toolchain"`
	Steps      []Step `json:"steps"`
}
type Step struct {
	Name           string `json:"name"`
	Command        string `json:"command"`
	Workdir        string `json:"workdir"`
	TimeoutSeconds int    `json:"timeoutSeconds"`
	Privilege      string `json:"privilege"`
}
type Runtime struct {
	Kind    string `json:"kind"`
	Command string `json:"command"`
	Health  Health `json:"health"`
}
type Health struct {
	Kind           string `json:"kind"`
	Path           string `json:"path"`
	Port           int    `json:"port"`
	Command        string `json:"command"`
	TimeoutSeconds int    `json:"timeoutSeconds"`
}
type Environment struct {
	ID          string       `json:"id"`
	Name        string       `json:"name"`
	Deployments []Deployment `json:"deployments"`
}
type NginxProxyRule struct {
	Location       string `json:"location"`
	TargetModuleID string `json:"targetModuleId,omitempty"`
	UpstreamURL    string `json:"upstreamUrl,omitempty"`
	StripPrefix    bool   `json:"stripPrefix,omitempty"`
	WebSocket      bool   `json:"webSocket,omitempty"`
	SSE            bool   `json:"sse,omitempty"`
}

type NginxDeploy struct {
	NginxSoftwareID string           `json:"nginxSoftwareId,omitempty"`
	SiteName        string           `json:"siteName,omitempty"`
	ServerName      string           `json:"serverName,omitempty"`
	ListenPort      int              `json:"listenPort,omitempty"`
	SPA             bool             `json:"spa,omitempty"`
	StaticDir       string           `json:"staticDir,omitempty"`
	ProxyRules      []NginxProxyRule `json:"proxyRules,omitempty"`
}

type Deployment struct {
	RuntimePolicy     *runtimepolicy.Policy      `json:"runtimePolicy,omitempty"`
	ID                string                     `json:"id"`
	ModuleID          string                     `json:"moduleId"`
	HostID            string                     `json:"hostId"`
	RuntimeSoftwareID string                     `json:"runtimeSoftwareId"`
	ManagedInstanceID string                     `json:"managedInstanceId,omitempty"`
	RecordedVersion   string                     `json:"recordedVersion,omitempty"`
	DeployMode        string                     `json:"deployMode,omitempty"`
	Profile           string                     `json:"profile,omitempty"`
	BindAddress       string                     `json:"bindAddress"`
	ServicePort       int                        `json:"servicePort,omitempty"`
	MemoryMiB         int                        `json:"memoryMiB"`
	StartCommand      string                     `json:"startCommand,omitempty"`
	HealthPath        string                     `json:"healthPath,omitempty"`
	Ports             []Port                     `json:"ports"`
	Variables         []Variable                 `json:"variables"`
	Nginx             *NginxDeploy               `json:"nginx,omitempty"`
	DependencyIDs     []string                   `json:"dependencyIds,omitempty"`
	ConfigDir         string                     `json:"configDir,omitempty"`
	ConfigFiles       []ConfigFileMeta           `json:"configFiles,omitempty"`
	ConfigDrafts      []deploy.ProjectConfigFile `json:"configDrafts,omitempty"`
	Mounts            []Mount                    `json:"mounts"`
	Logs              Logs                       `json:"logs"`
	ComputedAccessURL string                     `json:"computedAccessUrl,omitempty"`
}
type ConfigFileMeta struct {
	Filename        string   `json:"filename"`
	RemotePath      string   `json:"remotePath,omitempty"`
	Revision        string   `json:"revision,omitempty"`
	CredentialNames []string `json:"credentialNames,omitempty"`
	UpdatedAt       string   `json:"updatedAt,omitempty"`
}
type Port struct {
	HostPort      int    `json:"hostPort"`
	ContainerPort int    `json:"containerPort"`
	Protocol      string `json:"protocol"`
}
type Variable struct {
	Name               string `json:"name"`
	Value              string `json:"value"`
	CredentialID       string `json:"credentialId"`
	CredentialRevision string `json:"credentialRevision"`
}
type Mount struct {
	Source   string `json:"source"`
	Target   string `json:"target"`
	ReadOnly bool   `json:"readOnly"`
}
type Logs struct {
	Kind          string `json:"kind"`
	Directory     string `json:"directory"`
	Pattern       string `json:"pattern"`
	RetentionDays int    `json:"retentionDays"`
	MaxMiB        int    `json:"maxMiB"`
}
