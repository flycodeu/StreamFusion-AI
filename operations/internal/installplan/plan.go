package installplan

import (
	"encoding/json"

	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/serviceinstall"
)

type Source struct {
	serviceinstall.Source
	MaterialID string `json:"materialId,omitempty"`
}
type Check struct {
	Key     string `json:"key"`
	Status  string `json:"status"`
	Message string `json:"message"`
}
type Paths struct {
	Bin    string `json:"bin"`
	Logs   string `json:"logs"`
	Root   string `json:"root"`
	Data   string `json:"data"`
	Config string `json:"config"`
}
type PortMapping struct {
	Address       string `json:"address"`
	HostPort      int    `json:"hostPort"`
	ContainerPort int    `json:"containerPort"`
	Protocol      string `json:"protocol"`
	Key           string `json:"key,omitempty"`
}
type Plan struct {
	PrepareHostTerminal bool                         `json:"prepareHostTerminal,omitempty"`
	Node                *serviceinstall.NodeContext  `json:"node,omitempty"`
	Official            *serviceinstall.OfficialPlan `json:"official,omitempty"`
	ID                  string                       `json:"id"`
	TargetID            string                       `json:"targetId"`
	TargetSnapshot      string                       `json:"-"`
	HostVersion         string                       `json:"-"`
	SoftwareID          string                       `json:"-"`
	DirectoryName       string                       `json:"-"`
	Definition          serviceinstall.Definition    `json:"definition"`
	Config              serviceinstall.Config        `json:"config"`
	Source              Source                       `json:"source"`
	ExpiresAt           string                       `json:"expiresAt"`
	Checks              []Check                      `json:"checks"`
	Paths               Paths                        `json:"paths"`
	PortMappings        []PortMapping                `json:"portMappings"`
}

// Plan-private identity is part of the persisted snapshot, never a browser
// supplied field. The public plan response contains only actionable options.
type storedInstallPlan struct {
	Plan
	Snapshot      string `json:"targetSnapshot"`
	Version       string `json:"hostVersion"`
	Software      string `json:"softwareId"`
	DirectoryName string `json:"directoryName,omitempty"`
}

func (p Plan) Request() *serviceinstall.Request {
	return &serviceinstall.Request{SoftwareID: p.SoftwareID, DirectoryName: p.DirectoryName, BindingRevision: 1, Definition: p.Definition, Config: p.Config, Source: p.Source.Source, Official: p.Official, Node: p.Node, PrepareHostTerminal: p.PrepareHostTerminal}
}
func (p Plan) Snapshot() string {
	payload, _ := json.Marshal(storedInstallPlan{Plan: p, Snapshot: p.TargetSnapshot, Version: p.HostVersion, Software: p.SoftwareID, DirectoryName: p.DirectoryName})
	return string(payload)
}
func DecodeSnapshot(raw string) (Plan, error) {
	var stored storedInstallPlan
	err := deploy.StrictJSON([]byte(raw), &stored)
	p := stored.Plan
	p.TargetSnapshot, p.HostVersion, p.SoftwareID, p.DirectoryName = stored.Snapshot, stored.Version, stored.Software, stored.DirectoryName
	return p, err
}
