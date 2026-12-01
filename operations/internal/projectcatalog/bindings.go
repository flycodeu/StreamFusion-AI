package projectcatalog

import (
	"strings"
)

func (m Module) AllowsMultipleHostBindings() bool {
	return m.Catalog != nil && m.Catalog.Kind == "ALGORITHM"
}

func (m Module) ValidateDeploymentMode(mode, previousMode string) error {
	if m.AllowsMultipleHostBindings() && strings.TrimSpace(mode) == "STATIC" && strings.TrimSpace(previousMode) != "STATIC" {
		return Invalid("算法模块只能登记原生进程或 Docker 容器")
	}
	return nil
}

// Project and catalog edits must preserve an existing algorithm static binding
// without allowing a newly registered or reclassified binding to use that mode.
func ValidateDeploymentModes(project, previous Project) error {
	previousAlgorithms := map[string]bool{}
	for _, module := range previous.Modules {
		previousAlgorithms[module.ID] = module.AllowsMultipleHostBindings()
	}
	type bindingKey struct{ environment, module, deployment string }
	previousModes := map[bindingKey]string{}
	for _, environment := range previous.Environments {
		for _, deployment := range environment.Deployments {
			if previousAlgorithms[deployment.ModuleID] && strings.TrimSpace(deployment.DeployMode) == "STATIC" {
				previousModes[bindingKey{environment.ID, deployment.ModuleID, deployment.ID}] = deployment.DeployMode
			}
		}
	}
	modules := make(map[string]Module, len(project.Modules))
	for _, module := range project.Modules {
		modules[module.ID] = module
	}
	for _, environment := range project.Environments {
		for _, deployment := range environment.Deployments {
			key := bindingKey{environment.ID, deployment.ModuleID, deployment.ID}
			if err := modules[deployment.ModuleID].ValidateDeploymentMode(deployment.DeployMode, previousModes[key]); err != nil {
				return err
			}
		}
	}
	return nil
}

// A legacy unbound draft is allowed as the only binding. Its host must be set
// before another host can be registered for the module in that environment.
func DeploymentBindingConflict(existing []Deployment, candidate Deployment, multiHost bool) bool {
	for _, row := range existing {
		if row.ID == candidate.ID || row.ModuleID != candidate.ModuleID {
			continue
		}
		if !multiHost || row.HostID == "" || candidate.HostID == "" || row.HostID == candidate.HostID {
			return true
		}
	}
	return false
}

func ValidateDeploymentBindings(project Project) error {
	multiHost := make(map[string]bool, len(project.Modules))
	for _, module := range project.Modules {
		multiHost[module.ID] = module.AllowsMultipleHostBindings()
	}
	for _, environment := range project.Environments {
		for i, d := range environment.Deployments {
			if DeploymentBindingConflict(environment.Deployments[:i], d, multiHost[d.ModuleID]) {
				return Invalid("同一环境的普通模块只能登记一次；算法模块须登记在不同服务器")
			}
		}
	}
	return nil
}
