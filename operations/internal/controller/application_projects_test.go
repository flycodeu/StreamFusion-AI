package controller

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/google/uuid"
	"github.com/streamfusion-ai/operations/internal/projectcatalog"
)

func projectDraft28(name string) projectcatalog.Project {
	repositoryID, moduleID := uuid.NewString(), uuid.NewString()
	return projectcatalog.Project{
		Code: name, Name: name, Description: "同仓前后端项目",
		Repositories: []projectcatalog.Repository{{ID: repositoryID, Name: "主仓库", URL: "https://github.com/example/project.git", Branch: "main"}},
		Modules:      []projectcatalog.Module{{ID: moduleID, Name: "后端", RepositoryID: repositoryID, Directory: "backend", Build: projectcatalog.Build{Kind: "COMMAND", OutputPath: "target/app.jar", Steps: []projectcatalog.Step{{Name: "编译", Command: "mvn package"}}}, Runtime: projectcatalog.Runtime{Kind: "NATIVE"}}},
		Environments: []projectcatalog.Environment{{ID: uuid.NewString(), Name: "QA", Deployments: []projectcatalog.Deployment{{ID: uuid.NewString(), ModuleID: moduleID, Logs: projectcatalog.Logs{Kind: "FILE", Directory: "/srv/application/logs", Pattern: "*.log", RetentionDays: 30, MaxMiB: 1024}}}}},
	}
}

func TestApplicationProjectCRUDKeepsIdentityAndArchiveHistory(t *testing.T) {
	s, b := setup(t)
	b.login()
	p := applicationResponse(t, b.call("POST", "/application-projects", projectDraft28("智能化平台"), 200))
	if p.Version != "1" || p.CreatedAt == "" || len(p.Modules) != 1 || p.Modules[0].Build.Steps[0].TimeoutSeconds != 600 {
		t.Fatal("draft normalization failed", p)
	}
	original := p
	p.Description = "更新说明"
	p.Modules[0].Build.OutputPath = "target/new.jar"
	p = applicationResponse(t, b.call("PATCH", "/application-projects/"+p.ID, p, 200))
	if p.Version != "2" || p.Modules[0].ID != original.Modules[0].ID || p.Repositories[0].ID != original.Repositories[0].ID || p.CreatedAt != original.CreatedAt {
		t.Fatal("save changed stable identity", p)
	}
	b.call("PATCH", "/application-projects/"+p.ID, original, 409)
	loaded := applicationResponse(t, b.call("GET", "/application-projects/"+p.ID, nil, 200))
	if loaded.Description != p.Description || loaded.Modules[0].Build.OutputPath != "target/new.jar" {
		t.Fatal("stale write changed project")
	}
	p = applicationResponse(t, b.call("POST", "/application-projects/"+p.ID+"/archive", map[string]string{"version": p.Version}, 200))
	if !p.Archived {
		t.Fatal("archive did not persist")
	}
	if d := dataOf(t, b.call("GET", "/application-projects", nil, 200)); d["total"] != float64(0) {
		t.Fatal("archived project included by default", d)
	}
	if d := dataOf(t, b.call("GET", "/application-projects?archived=true&q=智能", nil, 200)); d["total"] != float64(1) {
		t.Fatal("archive search lost history", d)
	}
	p.Archived = false
	p = applicationResponse(t, b.call("PATCH", "/application-projects/"+p.ID, p, 200))
	if p.Archived || p.Version != "4" {
		t.Fatal("reactivation failed", p)
	}
	var jobs, locks int
	if err := s.DB.QueryRow("SELECT (SELECT count(*) FROM jobs),(SELECT count(*) FROM operation_locks)").Scan(&jobs, &locks); err != nil || jobs != 0 || locks != 0 {
		t.Fatal("configuration unexpectedly executed remote changes", jobs, locks, err)
	}
}

func TestApplicationProjectBindingReplacementAndCrossProjectRejectionAreAtomic(t *testing.T) {
	s, b := setup(t)
	b.login()
	p := applicationResponse(t, b.call("POST", "/application-projects", projectDraft28("主项目"), 200))
	oldID := p.Environments[0].Deployments[0].ID
	p.Environments[0].Deployments[0].ID = uuid.NewString()
	p = applicationResponse(t, b.call("PATCH", "/application-projects/"+p.ID, p, 200))
	var count int
	if err := s.DB.QueryRow("SELECT count(*) FROM application_deployments WHERE id=?", oldID).Scan(&count); err != nil || count != 0 {
		t.Fatal("discarded binding remained", count, err)
	}
	other := projectDraft28("另一个项目")
	other.Modules[0].ID = p.Modules[0].ID
	other.Environments[0].Deployments[0].ModuleID = p.Modules[0].ID
	b.call("POST", "/application-projects", other, 400)
	if err := s.DB.QueryRow("SELECT count(*) FROM application_projects").Scan(&count); err != nil || count != 1 {
		t.Fatal("rejected aggregate left partial project", count, err)
	}
	loaded := applicationResponse(t, b.call("GET", "/application-projects/"+p.ID, nil, 200))
	if loaded.Modules[0].Name != "后端" || loaded.Environments[0].Deployments[0].ID != p.Environments[0].Deployments[0].ID {
		t.Fatal("rejected write changed original project")
	}
	// A missing target fails in the same transaction and restores the old version.
	p.Modules[0].Build.HostID = uuid.NewString()
	b.call("PATCH", "/application-projects/"+p.ID, p, 400)
	loaded = applicationResponse(t, b.call("GET", "/application-projects/"+p.ID, nil, 200))
	if loaded.Version != p.Version || loaded.Modules[0].Build.HostID != "" {
		t.Fatal("reference validation was not atomic")
	}
}

func TestApplicationProjectDeleteOnlyRemovesConfirmedProjectAndChildren(t *testing.T) {
	s, b := setup(t)
	b.call("DELETE", "/application-projects/"+uuid.NewString(), map[string]string{"version": "1"}, 401)
	b.login()
	project := applicationResponse(t, b.call("POST", "/application-projects", projectDraft28("待删除项目"), 200))
	other := applicationResponse(t, b.call("POST", "/application-projects", projectDraft28("另一个项目"), 200))
	endpoint := "/application-projects/" + project.ID
	b.call("DELETE", endpoint, map[string]string{}, 400)
	b.call("DELETE", endpoint, map[string]string{"version": "0"}, 409)
	b.call("GET", endpoint, nil, 200)
	confirmation := map[string]string{"version": project.Version}
	b.call("DELETE", endpoint, confirmation, 200)
	b.call("DELETE", endpoint, confirmation, 404)
	b.call("GET", endpoint, nil, 404)
	kept := applicationResponse(t, b.call("GET", "/application-projects/"+other.ID, nil, 200))
	if kept.Version != other.Version || kept.Environments[0].Deployments[0].ID != other.Environments[0].Deployments[0].ID {
		t.Fatalf("deleting a project changed a different project: %+v", kept)
	}
	for _, table := range []string{"application_deployments", "application_environments", "application_modules", "application_repositories"} {
		var count int
		if err := s.DB.QueryRow("SELECT count(*) FROM "+table+" WHERE project_id=?", project.ID).Scan(&count); err != nil || count != 0 {
			t.Fatalf("project cleanup left rows in %s: count=%d err=%v", table, count, err)
		}
	}
	var audit, jobs int
	err := s.DB.QueryRow("SELECT (SELECT count(*) FROM audit WHERE object_id=? AND action='APPLICATION_PROJECT_DELETED'),(SELECT count(*) FROM jobs)", project.ID).Scan(&audit, &jobs)
	if err != nil || audit != 1 || jobs != 0 {
		t.Fatalf("unexpected delete receipt or remote mutation: audit=%d jobs=%d err=%v", audit, jobs, err)
	}
}

func TestApplicationProjectPaginationAndAuthentication(t *testing.T) {
	_, b := setup(t)
	b.call("GET", "/application-projects", nil, 401)
	b.call("POST", "/application-projects", map[string]string{"name": "未登录项目"}, 401)
	b.login()
	for i := range 13 {
		b.call("POST", "/application-projects", map[string]string{"name": fmt.Sprintf("分页项目%02d", i), "code": fmt.Sprintf("page-%02d", i)}, 200)
	}
	page := dataOf(t, b.call("GET", "/application-projects?page=2&pageSize=10&q=分页", nil, 200))
	if page["total"] != float64(13) || len(page["items"].([]any)) != 3 || page["page"] != float64(2) {
		t.Fatal("server pagination failed", page)
	}
	page = dataOf(t, b.call("GET", "/application-projects?page=3&q=分页", nil, 200))
	if len(page["items"].([]any)) != 0 || page["total"] != float64(13) {
		t.Fatal("empty page lost total", page)
	}
	b.call("GET", "/application-projects?page=0", nil, 400)
	b.call("GET", "/application-projects?archived=unknown", nil, 400)
}

func TestApplicationProjectCodesAreRequiredUniqueAndSearchable(t *testing.T) {
	_, b := setup(t)
	b.login()
	for _, code := range []string{"", "  ", strings.Repeat("a", 61), "app\ncode"} {
		b.call("POST", "/application-projects", projectcatalog.Project{Name: "无效项目", Code: code}, 400)
	}
	p := applicationResponse(t, b.call("POST", "/application-projects", projectcatalog.Project{Name: "主要项目", Code: " App-A ", Description: "保留项目说明"}, 200))
	if p.Code != "App-A" || p.Description != "保留项目说明" {
		t.Fatal("project code or description was not persisted", p)
	}
	response := b.call("POST", "/application-projects", projectcatalog.Project{Name: "另一个项目", Code: "app-a"}, 409)
	if !strings.Contains(response.Body.String(), "APPLICATION_CODE_DUPLICATED") || !strings.Contains(response.Body.String(), "项目代码已存在") {
		t.Fatal("duplicate code should have an actionable Chinese error", response.Body.String())
	}
	p = applicationResponse(t, b.call("POST", "/application-projects/"+p.ID+"/archive", map[string]string{"version": p.Version}, 200))
	b.call("POST", "/application-projects", projectcatalog.Project{Name: "归档代码不可复用", Code: "APP-A"}, 409)
	other := applicationResponse(t, b.call("POST", "/application-projects", projectcatalog.Project{Name: "第二项目", Code: "项目乙"}, 200))
	p.Code = other.Code
	b.call("PATCH", "/application-projects/"+p.ID, p, 409)
	loaded := applicationResponse(t, b.call("GET", "/application-projects/"+p.ID, nil, 200))
	if loaded.Code != "App-A" || loaded.Version != p.Version || !loaded.Archived {
		t.Fatal("failed code change modified project history", loaded)
	}
	loaded.Code = "New-App"
	loaded = applicationResponse(t, b.call("PATCH", "/application-projects/"+loaded.ID, loaded, 200))
	if loaded.Code != "New-App" || loaded.ID != p.ID || loaded.CreatedAt != p.CreatedAt {
		t.Fatal("code edit changed project identity", loaded)
	}
	page := dataOf(t, b.call("GET", "/application-projects?archived=all&q=nEw-aPp", nil, 200))
	if page["total"] != float64(1) || page["items"].([]any)[0].(map[string]any)["code"] != loaded.Code {
		t.Fatal("project code search failed", page)
	}
}

func TestApplicationProjectConcurrentDuplicateCodeKeepsOneProject(t *testing.T) {
	s, b := setup(t)
	b.login()
	results := make(chan *httptest.ResponseRecorder, 2)
	start := make(chan struct{})
	for i, code := range []string{"Concurrent-App", "concurrent-app"} {
		body, err := json.Marshal(projectcatalog.Project{Name: fmt.Sprintf("并发项目%d", i), Code: code})
		if err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest("POST", "http://127.0.0.1:19090"+api+"/application-projects", bytes.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("Origin", "http://127.0.0.1:19090")
		r.Header.Set("X-CSRF-Token", b.csrf)
		r.AddCookie(b.cookie)
		go func() {
			<-start
			w := httptest.NewRecorder()
			b.h.ServeHTTP(w, r)
			results <- w
		}()
	}
	close(start)
	codes := map[int]int{}
	for range 2 {
		response := <-results
		codes[response.Code]++
		if response.Code == 409 && !strings.Contains(response.Body.String(), "APPLICATION_CODE_DUPLICATED") {
			t.Fatal("unexpected duplicate response", response.Body.String())
		}
	}
	var projects, saves int
	if err := s.DB.QueryRow("SELECT (SELECT count(*) FROM application_projects),(SELECT count(*) FROM audit WHERE action='APPLICATION_PROJECT_SAVED')").Scan(&projects, &saves); err != nil {
		t.Fatal(err)
	}
	if codes[200] != 1 || codes[409] != 1 || projects != 1 || saves != 1 {
		t.Fatalf("statuses=%v projects=%d saves=%d", codes, projects, saves)
	}
}

func TestApplicationProjectRejectsUnsafeDraftAndSecretValues(t *testing.T) {
	tests := []struct {
		name   string
		change func(*projectcatalog.Project)
	}{
		{"credential in repository", func(p *projectcatalog.Project) {
			p.Repositories[0].URL = "https://user:private-token@github.com/a/b.git"
		}},
		{"local repository", func(p *projectcatalog.Project) { p.Repositories[0].URL = "file:///etc/passwd" }},
		{"outside module", func(p *projectcatalog.Project) { p.Modules[0].Directory = "../backend" }},
		{"absolute dockerfile", func(p *projectcatalog.Project) { p.Modules[0].Build.Dockerfile = "/etc/Dockerfile" }},
		{"glob output", func(p *projectcatalog.Project) { p.Modules[0].Build.OutputPath = "target/*.jar" }},
		{"root build account", func(p *projectcatalog.Project) { p.Modules[0].Build.Account = "root" }},
		{"cross project repository", func(p *projectcatalog.Project) { p.Modules[0].RepositoryID = uuid.NewString() }},
		{"duplicate module", func(p *projectcatalog.Project) { p.Modules = append(p.Modules, p.Modules[0]) }},
		{"duplicate environment", func(p *projectcatalog.Project) { p.Environments = append(p.Environments, p.Environments[0]) }},
		{"secret variable", func(p *projectcatalog.Project) {
			p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "API_TOKEN", Value: "do-not-store-this"}}
		}},
		{"secret URL", func(p *projectcatalog.Project) {
			p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "DATABASE_URL", Value: "postgres://user:do-not-store-this@db/project"}}
		}},
		{"secret connection string", func(p *projectcatalog.Project) {
			p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "CONNECTION_STRING", Value: "Server=db;Password=do-not-store-this;Database=project"}}
		}},
		{"mixed secret reference", func(p *projectcatalog.Project) {
			p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "TOKEN", Value: "plaintext", CredentialID: uuid.NewString(), CredentialRevision: "1"}}
		}},
		{"root mount", func(p *projectcatalog.Project) {
			p.Environments[0].Deployments[0].Mounts = []projectcatalog.Mount{{Source: "/", Target: "/host"}}
		}},
		{"unsafe log directory", func(p *projectcatalog.Project) { p.Environments[0].Deployments[0].Logs.Directory = "/srv/../etc" }},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			p := projectDraft28("测试项目")
			test.change(&p)
			if err := projectcatalog.NormalizeProject(&p); err == nil {
				t.Fatal("unsafe draft accepted")
			}
		})
	}
	_, b := setup(t)
	b.login()
	p := projectDraft28("HTTP校验")
	p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "DB_PASSWORD", Value: "must-not-persist"}}
	b.call("POST", "/application-projects", p, 400)
	for _, value := range []string{"postgres://user:must-not-persist@host/db", "Server=db;Pwd=must-not-persist;Database=app"} {
		p.Environments[0].Deployments[0].Variables = []projectcatalog.Variable{{Name: "CONNECTION_STRING", Value: value}}
		b.call("POST", "/application-projects", p, 400)
	}
	if response := b.call("GET", "/application-projects?archived=all", nil, 200).Body.String(); strings.Contains(response, "must-not-persist") {
		t.Fatal("rejected secret persisted")
	}
}

func TestApplicationProjectGitEndpointMatchesAccountWithoutRemoteCalls(t *testing.T) {
	s, b, host, account, remote := gitControllerFixture(t)
	accountID := account["id"].(string)
	remote.mu.Lock()
	before := remote.calls
	remote.mu.Unlock()
	check := func(name, address string, want int) {
		p := projectDraft28(name)
		p.Repositories[0].URL = address
		p.Repositories[0].GitAccountID = accountID
		p.Modules[0].Build.HostID = host
		response := b.call("POST", "/application-projects", p, want)
		if want == 200 {
			var envelope struct{ Data projectcatalog.Project }
			if err := json.Unmarshal(response.Body.Bytes(), &envelope); err != nil || envelope.Data.ID == "" {
				t.Fatal("save response invalid", err)
			}
		}
	}
	check("SSH用户不符", "ssh://other@git.example/team/repo.git", 400)
	check("SSH端口不符", "ssh://git@git.example:2222/team/repo.git", 400)
	check("SSH匹配", "ssh://git@git.example:22/team/repo.git", 200)
	if _, err := s.DB.Exec("UPDATE git_accounts SET ssh_port=2222 WHERE id=?", accountID); err != nil {
		t.Fatal(err)
	}
	check("SCP沿用非标准端口", "git@git.example:team/repo.git", 200)
	if _, err := s.DB.Exec("UPDATE git_accounts SET auth_method='HTTPS',ssh_port=8443 WHERE id=?", accountID); err != nil {
		t.Fatal(err)
	}
	check("HTTP拒绝Token", "http://git.example:8443/team/repo.git", 400)
	check("HTTPS端口不符", "https://git.example/team/repo.git", 400)
	check("HTTPS匹配", "https://git.example:8443/team/repo.git", 200)
	remote.mu.Lock()
	after := remote.calls
	remote.mu.Unlock()
	if after != before {
		t.Fatal("saving project unexpectedly connected to remote server")
	}
}
