package controller

import (
	"database/sql"
	"net/http"
	"regexp"
	"strings"

	"github.com/google/uuid"
	"github.com/streamfusion-ai/operations/internal/deploy"
	"github.com/streamfusion-ai/operations/internal/projectcatalog"
	"github.com/streamfusion-ai/operations/internal/projectconfig"
	"github.com/streamfusion-ai/operations/internal/validation"
)

type applicationCatalogRepository struct {
	ID                  string  `json:"id"`
	Name                string  `json:"name"`
	URL                 string  `json:"url"`
	Branch              string  `json:"branch"`
	GitAccountID        *string `json:"gitAccountId,omitempty"`
	JenkinsCredentialID *string `json:"jenkinsCredentialId,omitempty"`
}

type applicationCatalogModule struct {
	ID           string                        `json:"id"`
	Name         string                        `json:"name"`
	RepositoryID string                        `json:"repositoryId"`
	Directory    string                        `json:"directory"`
	Catalog      *projectcatalog.ModuleCatalog `json:"catalog"`
}

type applicationCatalogInput struct {
	Version      string                         `json:"version"`
	Code         *string                        `json:"code"`
	Name         *string                        `json:"name"`
	Description  *string                        `json:"description"`
	JenkinsURL   *string                        `json:"jenkinsUrl"`
	Archived     *bool                          `json:"archived"`
	Repositories []applicationCatalogRepository `json:"repositories"`
	Modules      []applicationCatalogModule     `json:"modules"`
}

var applicationProjectCodePattern = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,62}$`)

func preserveApplicationCatalog(p *projectcatalog.Project, old projectcatalog.Project) {
	if p.JenkinsURL == "" {
		p.JenkinsURL = old.JenkinsURL
	}
	catalogs := make(map[string]*projectcatalog.ModuleCatalog, len(old.Modules))
	for _, module := range old.Modules {
		catalogs[module.ID] = module.Catalog
	}
	for i := range p.Modules {
		if p.Modules[i].Catalog == nil {
			p.Modules[i].Catalog = catalogs[p.Modules[i].ID]
		}
	}
	previousRepos := map[string]projectcatalog.Repository{}
	for _, repo := range old.Repositories {
		previousRepos[repo.ID] = repo
	}
	for i := range p.Repositories {
		repo := &p.Repositories[i]
		if old := previousRepos[repo.ID]; repo.JenkinsCredentialID == "" && old.URL == repo.URL {
			repo.JenkinsCredentialID = old.JenkinsCredentialID
		}
	}
	deployments := map[string]projectcatalog.Deployment{}
	for _, environment := range old.Environments {
		for _, deployment := range environment.Deployments {
			deployments[deployment.ID] = deployment
		}
	}
	for i := range p.Environments {
		for j := range p.Environments[i].Deployments {
			deployment := &p.Environments[i].Deployments[j]
			if deployment.RecordedVersion == "" {
				deployment.RecordedVersion = deployments[deployment.ID].RecordedVersion
			}
			if deployment.ConfigDrafts == nil {
				deployment.ConfigDrafts = deployments[deployment.ID].ConfigDrafts
			}
		}
	}
}

func (h *HTTP) saveApplicationCatalog(w http.ResponseWriter, r *http.Request, s *session, id string) {
	var in applicationCatalogInput
	if decode(w, r, &in) != nil {
		h.fail(w, r, 400, "INVALID_INPUT", "项目档案字段或内容不正确，最多64 KiB")
		return
	}
	if len(in.Repositories) > 20 || len(in.Modules) > 40 {
		h.fail(w, r, 400, "APPLICATION_CONFIG_INVALID", "每项目最多20个仓库和40个模块")
		return
	}

	h.store.mu.Lock()
	defer h.store.mu.Unlock()
	tx, err := h.beginAuthorized(s)
	if err != nil {
		h.internal(w, r, err)
		return
	}
	defer tx.Rollback()

	project := projectcatalog.Project{ID: id}
	if id != "" {
		project, err = readApplicationProject(tx, id)
		if err != nil {
			h.opsError(w, r, err)
			return
		}
		if project.Version != in.Version {
			h.fail(w, r, 409, "VERSION_CONFLICT", "项目已被修改，请刷新后重试")
			return
		}
	}
	if in.Name != nil {
		project.Name = strings.TrimSpace(*in.Name)
	}
	if in.Code != nil {
		code := strings.ToLower(strings.TrimSpace(*in.Code))
		if code != "" {
			if !applicationProjectCodePattern.MatchString(code) {
				h.fail(w, r, 400, "APPLICATION_CONFIG_INVALID", "项目简称仅支持小写字母、数字、点、短横线或下划线（1～63 位）")
				return
			}
			project.Code = code
		}
	}
	if in.Description != nil {
		project.Description = strings.TrimSpace(*in.Description)
	}
	if !validation.Name(project.Name) || !projectcatalog.ValidText(project.Description, 2000) {
		h.fail(w, r, 400, "APPLICATION_CONFIG_INVALID", "请填写项目名称，说明最多2000字节")
		return
	}
	if in.JenkinsURL != nil {
		project.JenkinsURL = *in.JenkinsURL
		if err := projectcatalog.NormalizeJenkinsURL(&project.JenkinsURL); err != nil {
			h.applicationSaveError(w, r, err)
			return
		}
	}
	action := "APPLICATION_PROJECT_SAVED"
	if in.Archived != nil && project.Archived != *in.Archived {
		project.Archived = *in.Archived
		if project.Archived {
			action = "APPLICATION_PROJECT_ARCHIVED"
		} else {
			action = "APPLICATION_PROJECT_RESTORED"
		}
	}
	now := Now()
	if id == "" {
		project.ID = uuid.NewString()
		if project.Code == "" {
			project.Code = "project-" + project.ID
		}
		_, err = tx.Exec("INSERT INTO application_projects(id,code,name,description,jenkins_url,archived,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?)", project.ID, project.Code, project.Name, project.Description, project.JenkinsURL, project.Archived, now, now)
	} else {
		var result sql.Result
		result, err = tx.Exec("UPDATE application_projects SET code=?,name=?,description=?,jenkins_url=?,archived=?,version=version+1,updated_at=? WHERE id=? AND version=?", project.Code, project.Name, project.Description, project.JenkinsURL, project.Archived, now, id, in.Version)
		if err == nil {
			var count int64
			if count, err = result.RowsAffected(); err == nil && count == 0 {
				h.fail(w, r, 409, "VERSION_CONFLICT", "项目已被修改，请刷新后重试")
				return
			}
		}
	}
	previous := project
	if err == nil {
		err = saveApplicationCatalogChildren(tx, project, in)
	}
	if err == nil {
		project, err = readApplicationProject(tx, project.ID)
	}
	if err == nil {
		err = validateApplicationCatalogChildren(project)
	}
	if err == nil {
		err = projectcatalog.ValidateDeploymentModes(project, previous)
	}
	if err == nil {
		err = auditTx(tx, s.Username, action, project.ID, "SUCCESS", r.Context().Value(traceKey{}).(string))
	}
	if err == nil {
		err = tx.Commit()
	}
	if err != nil {
		h.applicationSaveError(w, r, err)
		return
	}
	h.success(w, r, project)
}

func (h *HTTP) deleteApplicationModule(w http.ResponseWriter, r *http.Request, s *session, projectID, moduleID string) {
	var in struct {
		Version string `json:"version"`
	}
	if decode(w, r, &in) != nil || in.Version == "" {
		h.fail(w, r, 400, "INVALID_INPUT", "请携带当前项目版本")
		return
	}
	h.store.mu.Lock()
	defer h.store.mu.Unlock()
	tx, err := h.beginAuthorized(s)
	if err != nil {
		h.internal(w, r, err)
		return
	}
	defer tx.Rollback()

	var version string
	var exists, referenced bool
	err = tx.QueryRow(`SELECT CAST(p.version AS TEXT),
		EXISTS(SELECT 1 FROM application_modules m WHERE m.project_id=p.id AND m.id=?),
		EXISTS(SELECT 1 FROM application_deployments d WHERE d.project_id=p.id AND d.module_id=?)
		FROM application_projects p WHERE p.id=?`, moduleID, moduleID, projectID).Scan(&version, &exists, &referenced)
	if err != nil {
		h.opsError(w, r, err)
		return
	}
	if version != in.Version {
		h.fail(w, r, 409, "VERSION_CONFLICT", "项目已被修改，请刷新后重试")
		return
	}
	if !exists {
		h.fail(w, r, 404, "NOT_FOUND", "项目模块不存在")
		return
	}
	if !referenced {
		// Keep any new foreign-key references protected too, without rewriting them.
		_, err = tx.Exec("DELETE FROM application_modules WHERE project_id=? AND id=?", projectID, moduleID)
	}
	if referenced || err != nil && strings.Contains(err.Error(), "FOREIGN KEY constraint failed") {
		h.fail(w, r, 409, "APPLICATION_MODULE_IN_USE", "请先解除该模块关联的环境或服务实例")
		return
	}
	if err == nil {
		_, err = tx.Exec("UPDATE application_projects SET version=version+1,updated_at=? WHERE id=?", Now(), projectID)
	}
	var project projectcatalog.Project
	if err == nil {
		project, err = readApplicationProject(tx, projectID)
	}
	if err == nil {
		err = auditTx(tx, s.Username, "APPLICATION_MODULE_DELETED", moduleID, "SUCCESS", r.Context().Value(traceKey{}).(string))
	}
	if err == nil {
		err = tx.Commit()
	}
	if err != nil {
		h.internal(w, r, err)
		return
	}
	h.success(w, r, project)
}

func saveApplicationCatalogChildren(tx *sql.Tx, project projectcatalog.Project, in applicationCatalogInput) error {
	if len(in.Repositories) == 0 && len(in.Modules) == 0 {
		return nil
	}
	seen := map[string]bool{}
	assign := func(id *string) error {
		if *id == "" {
			*id = uuid.NewString()
		}
		if !deploy.ID.MatchString(*id) || seen[*id] {
			return projectcatalog.Invalid("配置条目标识重复或无效，请刷新后重试")
		}
		seen[*id] = true
		return nil
	}
	var repositoryPosition, modulePosition int
	if err := tx.QueryRow(`SELECT coalesce((SELECT max(position)+1 FROM application_repositories WHERE project_id=?),0),
		coalesce((SELECT max(position)+1 FROM application_modules WHERE project_id=?),0)`, project.ID, project.ID).Scan(&repositoryPosition, &modulePosition); err != nil {
		return err
	}
	repositories := make(map[string]projectcatalog.Repository, len(project.Repositories)+len(in.Repositories))
	for _, repository := range project.Repositories {
		repositories[repository.ID] = repository
	}
	for _, item := range in.Repositories {
		if err := assign(&item.ID); err != nil {
			return err
		}
		old, exists := repositories[item.ID]
		gitAccountID := old.GitAccountID
		if item.GitAccountID != nil {
			gitAccountID = strings.TrimSpace(*item.GitAccountID)
		}
		jenkinsCredentialID := old.JenkinsCredentialID
		if item.JenkinsCredentialID != nil {
			jenkinsCredentialID = *item.JenkinsCredentialID
		} else if strings.TrimSpace(item.URL) != old.URL {
			jenkinsCredentialID = ""
		}
		repository := projectcatalog.Repository{ID: item.ID, Name: item.Name, URL: item.URL, Branch: item.Branch, GitAccountID: gitAccountID, JenkinsCredentialID: jenkinsCredentialID}
		if err := projectcatalog.NormalizeRepository(&repository); err != nil {
			return projectcatalog.Invalid(err.Error())
		}
		if repository.GitAccountID != "" && (!exists || old.GitAccountID != repository.GitAccountID || old.URL != repository.URL) {
			if err := validateApplicationReferences(tx, projectcatalog.Project{Repositories: []projectcatalog.Repository{repository}}); err != nil {
				return err
			}
		}
		var err error
		if exists {
			_, err = tx.Exec("UPDATE application_repositories SET name=?,url=?,git_account_id=nullif(?,''),branch=?,jenkins_credential_id=? WHERE id=? AND project_id=?", repository.Name, repository.URL, repository.GitAccountID, repository.Branch, repository.JenkinsCredentialID, repository.ID, project.ID)
		} else {
			_, err = tx.Exec(`INSERT INTO application_repositories(id,project_id,name,url,git_account_id,branch,position,jenkins_credential_id)
				VALUES(?,?,?,?,nullif(?,''),?,?,?)`, repository.ID, project.ID, repository.Name, repository.URL, repository.GitAccountID, repository.Branch, repositoryPosition, repository.JenkinsCredentialID)
			repositoryPosition++
		}
		if err != nil {
			return err
		}
		repositories[repository.ID] = repository
	}

	modules := make(map[string]bool, len(project.Modules))
	for _, module := range project.Modules {
		modules[module.ID] = true
	}
	for _, item := range in.Modules {
		if err := assign(&item.ID); err != nil {
			return err
		}
		item.Name, item.Directory = strings.TrimSpace(item.Name), strings.TrimSpace(item.Directory)
		if item.Directory == "" {
			item.Directory = "."
		}
		if !validation.Name(item.Name) || !projectconfig.ValidRelativePath(item.Directory) {
			return projectcatalog.Invalid("请填写模块名称和仓库内相对目录，仓库根目录填写 .")
		}
		if _, exists := repositories[item.RepositoryID]; item.RepositoryID != "" && !exists {
			return projectcatalog.Invalid("模块只能使用本项目的仓库")
		}
		if err := item.Catalog.Normalize(); err != nil {
			return err
		}
		var err error
		if modules[item.ID] {
			config := `json_set(config_json,'$.name',?,'$.repositoryId',?,'$.directory',?)`
			args := []any{item.Name, item.RepositoryID, item.Directory, item.Name, item.RepositoryID, item.Directory}
			if item.Catalog != nil {
				config = `json_set(` + config + `,'$.catalog',json(?))`
				args = append(args, jsonText(item.Catalog))
			}
			_, err = tx.Exec("UPDATE application_modules SET name=?,repository_id=nullif(?,''),directory=?,config_json="+config+" WHERE id=? AND project_id=?", append(args, item.ID, project.ID)...)
		} else {
			if item.Catalog == nil {
				item.Catalog = &projectcatalog.ModuleCatalog{}
			}
			module := projectcatalog.Module{
				ID: item.ID, Name: item.Name, RepositoryID: item.RepositoryID, Directory: item.Directory, Catalog: item.Catalog,
				Build:   projectcatalog.Build{Kind: "COMMAND", Context: ".", Steps: []projectcatalog.Step{}},
				Runtime: projectcatalog.Runtime{Kind: "NATIVE", Health: projectcatalog.Health{Kind: "NONE"}},
			}
			_, err = tx.Exec("INSERT INTO application_modules(id,project_id,name,repository_id,directory,config_json,position) VALUES(?,?,?,nullif(?,''),?,?,?)", module.ID, project.ID, module.Name, module.RepositoryID, module.Directory, jsonText(module), modulePosition)
			modulePosition++
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func validateApplicationCatalogChildren(project projectcatalog.Project) error {
	if len(project.Repositories) > 20 || len(project.Modules) > 40 {
		return projectcatalog.Invalid("每项目最多20个仓库和40个模块")
	}
	ids := map[string]bool{}
	for _, environment := range project.Environments {
		ids[environment.ID] = true
		for _, deployment := range environment.Deployments {
			ids[deployment.ID] = true
		}
	}
	repositories := map[string]bool{}
	for _, repository := range project.Repositories {
		name := strings.ToLower(repository.Name)
		if ids[repository.ID] || repositories[name] {
			return projectcatalog.Invalid("仓库标识或名称不能重复")
		}
		ids[repository.ID], repositories[name] = true, true
	}
	modules := map[string]bool{}
	for _, module := range project.Modules {
		name := strings.ToLower(module.Name)
		if ids[module.ID] || modules[name] {
			return projectcatalog.Invalid("模块标识或名称不能重复")
		}
		ids[module.ID], modules[name] = true, true
	}
	return projectcatalog.ValidateDeploymentBindings(project)
}
