package controller

import (
	"database/sql"
	"errors"
	"strings"

	"github.com/streamfusion-ai/operations/internal/projectcatalog"
)

func validateApplicationDeploymentRefs(tx *sql.Tx, d projectcatalog.Deployment) error {
	for _, v := range d.Variables {
		if v.CredentialID != "" {
			var count int
			err := tx.QueryRow("SELECT count(*) FROM credential_refs WHERE id=? AND CAST(revision AS TEXT)=? AND revoked_at IS NULL AND kind IN ('PASSWORD','TOKEN')", v.CredentialID, v.CredentialRevision).Scan(&count)
			if err != nil {
				return err
			}
			if count != 1 {
				return projectcatalog.Invalid("所选密码或Token凭据修订不存在或已撤销")
			}
		}
	}
	if d.Nginx != nil && d.Nginx.NginxSoftwareID != "" {
		if d.HostID == "" {
			return projectcatalog.Invalid("选择 Nginx 实例前请先选择运行服务器")
		}
		var ok bool
		err := tx.QueryRow(`SELECT EXISTS(SELECT 1
			FROM software_instances s LEFT JOIN jobs j ON j.id=s.last_job_id
			WHERE s.id=? AND s.host_id=?
			AND (s.software_type='NGINX' OR lower(json_extract(s.installation_json,'$.definition.catalogKey'))='nginx' OR lower(json_extract(s.installation_json,'$.recipeKey'))='nginx')
			AND s.management_mode<>'RELEASED' AND s.installation_status<>'UNINSTALLED' AND s.actual_state<>'REMOVED'
			AND NOT COALESCE(j.kind IN ('SOFTWARE_UNINSTALL','SOFTWARE_UNMANAGE','PLUGIN_REMOVE') AND j.status IN ('QUEUED','RUNNING','UNKNOWN'),0))`,
			d.Nginx.NginxSoftwareID, d.HostID).Scan(&ok)
		if err != nil {
			return err
		}
		if !ok {
			return projectcatalog.Invalid("所选 Nginx 实例须已安装于当前服务器且未被卸载")
		}
	}
	for _, depID := range d.DependencyIDs {
		var ok bool
		err := tx.QueryRow(`SELECT EXISTS(SELECT 1 FROM software_instances
			WHERE id=? AND management_mode<>'RELEASED' AND installation_status<>'UNINSTALLED' AND actual_state<>'REMOVED')`, depID).Scan(&ok)
		if err != nil {
			return err
		}
		if !ok {
			return projectcatalog.Invalid("关联的依赖软件不存在或已卸载")
		}
	}
	return nil
}

func validateApplicationReferences(tx *sql.Tx, p projectcatalog.Project) error {
	accounts := map[string]gitAccount{}
	for _, r := range p.Repositories {
		if r.GitAccountID == "" {
			continue
		}
		a, err := scanGitAccount(tx.QueryRow("SELECT "+gitAccountColumns+" FROM git_accounts WHERE id=? AND deleted_at=''", r.GitAccountID))
		if err != nil {
			if errors.Is(err, sql.ErrNoRows) {
				return projectcatalog.Invalid("所选Git账号不存在，请刷新")
			}
			return err
		}
		endpoint, err := projectcatalog.ParseRepositoryEndpoint(r.URL)
		if err != nil {
			return err
		}
		if endpoint.Host != "" && (!strings.EqualFold(endpoint.Host, a.SSHHost) || endpoint.Method != a.AuthMethod) {
			return projectcatalog.Invalid("仓库地址与Git账号的服务地址或认证方式不匹配")
		}
		if endpoint.Host != "" && endpoint.Method == "HTTPS" && (endpoint.Scheme != "https" || endpoint.Port != a.SSHPort) {
			return projectcatalog.Invalid("HTTPS凭据需要HTTPS仓库地址，端口须与Git账号一致")
		}
		if endpoint.Method == "SSH" && (endpoint.Port != 0 && endpoint.Port != a.SSHPort || endpoint.User != "" && endpoint.User != a.SSHUser) {
			return projectcatalog.Invalid("SSH仓库的登录账号或端口与Git账号不匹配")
		}
		accounts[r.ID] = a
	}
	checkHost := func(id string) error {
		if id == "" {
			return nil
		}
		var count int
		if err := tx.QueryRow("SELECT count(*) FROM targets WHERE id=?", id).Scan(&count); err != nil {
			return err
		}
		if count != 1 {
			return projectcatalog.Invalid("所选主机不存在，请刷新")
		}
		return nil
	}
	checkSoftware := func(id, host string) error {
		if id == "" {
			return nil
		}
		if host == "" {
			return projectcatalog.Invalid("选择运行环境前请先选择对应主机")
		}
		var target, mode, status, jobKind, jobStatus string
		err := tx.QueryRow("SELECT s.host_id,s.management_mode,s.installation_status,coalesce(j.kind,''),coalesce(j.status,'') FROM software_instances s LEFT JOIN jobs j ON j.id=s.last_job_id WHERE s.id=?", id).Scan(&target, &mode, &status, &jobKind, &jobStatus)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if err != nil || mode == "RELEASED" || status == "UNINSTALLED" {
			return projectcatalog.Invalid("所选运行环境不存在或已解除管理")
		}
		if host != "" && target != host {
			return projectcatalog.Invalid("所选运行环境与主机不匹配")
		}
		if (jobKind == "SOFTWARE_UNINSTALL" || jobKind == "SOFTWARE_UNMANAGE" || jobKind == "PLUGIN_REMOVE") && (jobStatus == "QUEUED" || jobStatus == "RUNNING" || jobStatus == "UNKNOWN") {
			return projectcatalog.Invalid("所选运行环境正在移除或结果待确认，请先核对原操作")
		}
		return nil
	}
	for _, m := range p.Modules {
		if err := checkHost(m.Build.HostID); err != nil {
			return err
		}
		if err := checkSoftware(m.Build.SoftwareID, m.Build.HostID); err != nil {
			return err
		}
		if a, ok := accounts[m.RepositoryID]; ok && (m.Build.HostID != "" && a.HostID != m.Build.HostID || m.Build.Account != "" && a.SystemAccount != m.Build.Account) {
			return projectcatalog.Invalid("构建主机及系统账号须与所选Git账号一致")
		}
	}
	moduleNames := make(map[string]string, len(p.Modules))
	for _, m := range p.Modules {
		moduleNames[m.ID] = m.Name
	}
	for _, e := range p.Environments {
		for _, d := range e.Deployments {
			if err := checkManagedInstance(tx, d.ManagedInstanceID, d.HostID, e.Name); err != nil {
				return err
			}
			if err := checkModuleRuntimeRole(tx, moduleNames[d.ModuleID], d.ID, d.RuntimeSoftwareID); err != nil {
				return err
			}
			if err := checkHost(d.HostID); err != nil {
				return err
			}
			if err := checkSoftware(d.RuntimeSoftwareID, d.HostID); err != nil {
				return err
			}
			if err := validateApplicationDeploymentRefs(tx, d); err != nil {
				return err
			}
		}
	}
	return nil
}
