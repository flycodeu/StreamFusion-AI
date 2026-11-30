-- Controller schema 36 extracted from the complete historical migration chain.
CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, checksum TEXT NOT NULL, release TEXT NOT NULL, created_at TEXT NOT NULL);

CREATE TABLE controller_state (id INTEGER PRIMARY KEY CHECK(id=1), controller_id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, version INTEGER NOT NULL DEFAULT 1, created_at TEXT NOT NULL);

CREATE TABLE admins (id TEXT PRIMARY KEY, username TEXT NOT NULL UNIQUE, password_hash BLOB NOT NULL, session_generation INTEGER NOT NULL DEFAULT 1, failed_attempts INTEGER NOT NULL DEFAULT 0, locked_until INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL);

CREATE TABLE sessions (token_hash TEXT PRIMARY KEY, admin_id TEXT REFERENCES admins(id), csrf TEXT NOT NULL, generation INTEGER NOT NULL, created_at INTEGER NOT NULL, last_seen INTEGER NOT NULL, expires_at INTEGER NOT NULL);

CREATE INDEX sessions_admin ON sessions(admin_id);

CREATE INDEX sessions_expiry ON sessions(expires_at);

CREATE TABLE audit (id TEXT PRIMARY KEY, actor TEXT NOT NULL, action TEXT NOT NULL, object_id TEXT NOT NULL, result TEXT NOT NULL, trace_id TEXT NOT NULL, created_at TEXT NOT NULL);

CREATE INDEX audit_created ON audit(created_at DESC, id DESC);

CREATE TABLE credential_refs (id TEXT NOT NULL, revision INTEGER NOT NULL, name TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('PASSWORD','TOKEN','SSH_KEY')), material TEXT NOT NULL, created_at TEXT NOT NULL, revoked_at TEXT, PRIMARY KEY(id, revision));

CREATE TABLE targets(id TEXT PRIMARY KEY,name TEXT NOT NULL UNIQUE,install_root TEXT NOT NULL,kind TEXT NOT NULL DEFAULT 'LOCAL' CHECK(kind IN ('LOCAL','SSH')),address TEXT NOT NULL DEFAULT '127.0.0.1',ssh_port INTEGER NOT NULL DEFAULT 22,ssh_user TEXT NOT NULL DEFAULT '',host_fingerprint TEXT NOT NULL DEFAULT '',credential_id TEXT,credential_revision INTEGER,version INTEGER NOT NULL DEFAULT 1,observation_json TEXT NOT NULL DEFAULT '{}',observed_at TEXT NOT NULL DEFAULT '',created_at TEXT NOT NULL, maintenance INTEGER NOT NULL DEFAULT 0 CHECK(maintenance IN (0,1)), capabilities_json TEXT NOT NULL DEFAULT '{}',FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision),UNIQUE(address,ssh_port,install_root));

CREATE TABLE component_bindings(id TEXT PRIMARY KEY,config_json TEXT NOT NULL,credential_id TEXT,credential_revision INTEGER,created_at TEXT NOT NULL,FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE TABLE instances(id TEXT PRIMARY KEY,name TEXT NOT NULL,target_id TEXT NOT NULL REFERENCES targets(id),version INTEGER NOT NULL DEFAULT 1,draft_revision INTEGER NOT NULL DEFAULT 1,applied_generation INTEGER NOT NULL DEFAULT 0,draft_json TEXT NOT NULL,current_release_id TEXT,previous_release_id TEXT,created_at TEXT NOT NULL,
 FOREIGN KEY(id,current_release_id) REFERENCES releases(instance_id,id), FOREIGN KEY(id,previous_release_id) REFERENCES releases(instance_id,id), UNIQUE(target_id,name));

CREATE TABLE releases(id TEXT PRIMARY KEY,instance_id TEXT NOT NULL REFERENCES instances(id),artifact_id TEXT NOT NULL REFERENCES artifacts(id),snapshot_json TEXT NOT NULL,created_at TEXT NOT NULL,UNIQUE(instance_id,id));

CREATE TABLE release_bindings(release_id TEXT NOT NULL REFERENCES releases(id),binding_id TEXT NOT NULL REFERENCES component_bindings(id),PRIMARY KEY(release_id,binding_id));

CREATE TABLE release_credentials(release_id TEXT NOT NULL REFERENCES releases(id),credential_id TEXT NOT NULL,credential_revision INTEGER NOT NULL,PRIMARY KEY(release_id,credential_id,credential_revision),FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE TABLE operation_plans(id TEXT PRIMARY KEY,instance_id TEXT NOT NULL REFERENCES instances(id),snapshot_json TEXT NOT NULL,expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE TABLE observations(instance_id TEXT PRIMARY KEY REFERENCES instances(id),payload_json TEXT NOT NULL,observed_at TEXT NOT NULL);

CREATE INDEX releases_instance ON releases(instance_id,created_at DESC);

CREATE INDEX releases_artifact ON releases(artifact_id);

CREATE TABLE plugin_installations(id TEXT PRIMARY KEY,target_id TEXT NOT NULL REFERENCES targets(id),plugin_key TEXT NOT NULL,plugin_version TEXT NOT NULL,kind TEXT NOT NULL CHECK(kind IN ('JAVA_RUNTIME','MAVEN_JDK_BUILD')),install_mode TEXT NOT NULL CHECK(install_mode='DOCKER_IMAGE'),image_ref TEXT NOT NULL,image_digest TEXT NOT NULL,image_id TEXT NOT NULL,recipe_revision TEXT NOT NULL,platform TEXT NOT NULL, status TEXT NOT NULL CHECK(status IN ('INSTALLING','READY','FAILED','UNKNOWN','REMOVING')),observed_version TEXT NOT NULL DEFAULT '',last_job_id TEXT NOT NULL,reference_count INTEGER NOT NULL DEFAULT 0,error_code TEXT NOT NULL DEFAULT '',observed_at TEXT NOT NULL DEFAULT '',version INTEGER NOT NULL DEFAULT 1,created_at TEXT NOT NULL,updated_at TEXT NOT NULL,UNIQUE(target_id,plugin_key,plugin_version,image_digest));

CREATE TABLE plugin_install_plans(id TEXT PRIMARY KEY,target_id TEXT NOT NULL REFERENCES targets(id),plugin_key TEXT NOT NULL,plugin_version TEXT NOT NULL,kind TEXT NOT NULL CHECK(kind IN ('JAVA_RUNTIME','MAVEN_JDK_BUILD')),image_digest TEXT NOT NULL,recipe_revision TEXT NOT NULL,snapshot_json TEXT NOT NULL,status TEXT NOT NULL CHECK(status IN ('DRAFT','SUBMITTED','EXPIRED')),expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE INDEX plugin_installations_target ON plugin_installations(target_id,created_at DESC);

CREATE INDEX plugin_installations_status ON plugin_installations(status,updated_at DESC);

CREATE INDEX plugin_plans_target ON plugin_install_plans(target_id,created_at DESC);

CREATE TABLE "artifacts"(id TEXT PRIMARY KEY,name TEXT NOT NULL,archive_sha256 TEXT NOT NULL,byte_size INTEGER NOT NULL,image_id TEXT NOT NULL,created_at TEXT NOT NULL,recipe TEXT NOT NULL DEFAULT 'java-compose-v1' CHECK(recipe IN ('java-compose-v1','preview-node-v1','zlm-direct-v1')), runtime_environment_json TEXT);

CREATE TABLE host_fingerprint_challenges(token_hash TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),address TEXT NOT NULL,ssh_port INTEGER NOT NULL,ssh_user TEXT NOT NULL,credential_id TEXT NOT NULL,credential_revision INTEGER NOT NULL,host_fingerprint TEXT NOT NULL,expires_at TEXT NOT NULL,FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE INDEX host_fingerprint_expiry ON host_fingerprint_challenges(expires_at);

CREATE TABLE software_instances(id TEXT PRIMARY KEY,name TEXT NOT NULL,host_id TEXT NOT NULL REFERENCES targets(id),software_type TEXT NOT NULL,software_version TEXT NOT NULL DEFAULT '',runtime_kind TEXT NOT NULL CHECK(runtime_kind IN ('SYSTEMD','DOCKER','TOOL')),locator TEXT NOT NULL,management_mode TEXT NOT NULL DEFAULT 'OBSERVE' CHECK(management_mode IN ('OBSERVE','MANAGED','RELEASED')),desired_state TEXT NOT NULL DEFAULT 'UNCHANGED',actual_state TEXT NOT NULL DEFAULT 'UNKNOWN',observation_json TEXT NOT NULL DEFAULT '{}',observed_at TEXT NOT NULL DEFAULT '',identity_hash TEXT NOT NULL DEFAULT '',binding_revision INTEGER NOT NULL DEFAULT 0,version INTEGER NOT NULL DEFAULT 1,last_job_id TEXT NOT NULL DEFAULT '',error_code TEXT NOT NULL DEFAULT '',data_ownership TEXT NOT NULL DEFAULT 'EXTERNAL',created_at TEXT NOT NULL,updated_at TEXT NOT NULL, attempt_json TEXT NOT NULL DEFAULT '{}', observation_revision INTEGER NOT NULL DEFAULT 0, observation_identity TEXT NOT NULL DEFAULT '', install_plan_id TEXT REFERENCES software_install_plans(id), installation_json TEXT NOT NULL DEFAULT '{}', installation_status TEXT NOT NULL DEFAULT '', configuration_job_id TEXT NOT NULL DEFAULT '', installation_evidence_json TEXT NOT NULL DEFAULT '{}', node_environment_id TEXT REFERENCES node_environments(id));

CREATE UNIQUE INDEX software_active_identity ON software_instances(host_id,runtime_kind,locator) WHERE management_mode<>'RELEASED';

CREATE INDEX software_host ON software_instances(host_id,created_at DESC);

CREATE TABLE software_unmanage_receipts(actor_id TEXT NOT NULL REFERENCES admins(id),idempotency_key TEXT NOT NULL,software_instance_id TEXT NOT NULL REFERENCES software_instances(id),request_hash TEXT NOT NULL,created_at TEXT NOT NULL,PRIMARY KEY(actor_id,idempotency_key));

CREATE TABLE host_observation_snapshots(host_id TEXT PRIMARY KEY REFERENCES targets(id) ON DELETE CASCADE,identity TEXT NOT NULL,confirmed_json TEXT NOT NULL DEFAULT '{}',attempt_json TEXT NOT NULL DEFAULT '{}',revision INTEGER NOT NULL DEFAULT 0);

CREATE TABLE observation_plans(host_id TEXT PRIMARY KEY REFERENCES targets(id) ON DELETE CASCADE,enabled INTEGER NOT NULL DEFAULT 1,identity TEXT NOT NULL DEFAULT '',resource_due INTEGER NOT NULL DEFAULT 0,software_due INTEGER NOT NULL DEFAULT 0,software_cursor TEXT NOT NULL DEFAULT '',failures INTEGER NOT NULL DEFAULT 0,auth_paused INTEGER NOT NULL DEFAULT 0);

CREATE TABLE observation_batches(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),actor_generation INTEGER NOT NULL,idempotency_key TEXT NOT NULL,request_hash TEXT NOT NULL,scope_hash TEXT NOT NULL,trace_id TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'QUEUED',created_at TEXT NOT NULL,updated_at TEXT NOT NULL,UNIQUE(actor_id,idempotency_key));

CREATE TABLE observation_batch_items(batch_id TEXT NOT NULL REFERENCES observation_batches(id) ON DELETE CASCADE,object_id TEXT NOT NULL,host_id TEXT NOT NULL,kind TEXT NOT NULL,config_hash TEXT NOT NULL,name TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'QUEUED',error_code TEXT NOT NULL DEFAULT '',observed_at TEXT NOT NULL DEFAULT '',PRIMARY KEY(batch_id,object_id));

CREATE INDEX observation_items_pending ON observation_batch_items(host_id,status);

CREATE TABLE observation_batch_requests(actor_id TEXT NOT NULL REFERENCES admins(id),idempotency_key TEXT NOT NULL,request_hash TEXT NOT NULL,batch_id TEXT NOT NULL REFERENCES observation_batches(id) ON DELETE CASCADE,PRIMARY KEY(actor_id,idempotency_key));

CREATE TABLE installation_materials(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),name TEXT NOT NULL,definition_json TEXT NOT NULL,sha256 TEXT NOT NULL,byte_size INTEGER NOT NULL,status TEXT NOT NULL,image_id TEXT NOT NULL DEFAULT '',platform TEXT NOT NULL DEFAULT '',error_code TEXT NOT NULL DEFAULT '',idempotency_key TEXT NOT NULL,request_hash TEXT NOT NULL,created_at TEXT NOT NULL,updated_at TEXT NOT NULL, runtime_mode TEXT NOT NULL DEFAULT 'DOCKER',UNIQUE(actor_id,idempotency_key));

CREATE TABLE software_install_plans(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),target_id TEXT NOT NULL REFERENCES targets(id),material_id TEXT REFERENCES installation_materials(id),snapshot_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'DRAFT',expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE TABLE software_install_credentials(plan_id TEXT NOT NULL REFERENCES software_install_plans(id),credential_id TEXT NOT NULL,credential_revision INTEGER NOT NULL,PRIMARY KEY(plan_id,credential_id,credential_revision),FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE INDEX software_install_plans_target ON software_install_plans(target_id,created_at);

CREATE INDEX installation_material_status ON installation_materials(status,created_at);

CREATE TABLE software_configuration_plans(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),target_id TEXT NOT NULL REFERENCES targets(id),software_id TEXT NOT NULL REFERENCES software_instances(id),snapshot_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'DRAFT',expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE TABLE software_configuration_credentials(plan_id TEXT NOT NULL REFERENCES software_configuration_plans(id),credential_id TEXT NOT NULL,credential_revision INTEGER NOT NULL,PRIMARY KEY(plan_id,credential_id,credential_revision),FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE INDEX configuration_plans_software ON software_configuration_plans(software_id,created_at);

CREATE TABLE host_firewall_observations(host_id TEXT PRIMARY KEY REFERENCES targets(id) ON DELETE CASCADE,target_snapshot TEXT NOT NULL,payload_json TEXT NOT NULL,attempt_code TEXT NOT NULL DEFAULT '',attempt_at TEXT NOT NULL,trace_id TEXT NOT NULL);

CREATE TABLE firewall_plans(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),target_id TEXT NOT NULL REFERENCES targets(id),target_snapshot TEXT NOT NULL,change_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'DRAFT',expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE TABLE node_environments(id TEXT PRIMARY KEY,host_id TEXT NOT NULL REFERENCES targets(id),name TEXT NOT NULL,account TEXT NOT NULL,account_uid INTEGER NOT NULL,root_path TEXT NOT NULL,manager_type TEXT NOT NULL CHECK(manager_type IN ('NVM','SYSTEM')),management_mode TEXT NOT NULL CHECK(management_mode IN ('MANAGED','OBSERVE','RELEASED')),nvm_version TEXT NOT NULL DEFAULT '',nvm_hash TEXT NOT NULL DEFAULT '',desired_default_software_id TEXT REFERENCES software_instances(id),observed_default_version TEXT NOT NULL DEFAULT '',observation_json TEXT NOT NULL DEFAULT '{}',observed_at TEXT NOT NULL DEFAULT '',error_code TEXT NOT NULL DEFAULT '',version INTEGER NOT NULL DEFAULT 1,last_job_id TEXT NOT NULL DEFAULT '',created_at TEXT NOT NULL,updated_at TEXT NOT NULL);

CREATE UNIQUE INDEX node_environment_active_identity ON node_environments(host_id,account_uid,root_path) WHERE management_mode<>'RELEASED';

CREATE UNIQUE INDEX node_version_active ON software_instances(node_environment_id,software_version) WHERE node_environment_id IS NOT NULL AND management_mode<>'RELEASED' AND installation_status NOT IN ('FAILED','CANCELLED','UNINSTALLED');

CREATE TABLE node_environment_plans(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),host_id TEXT NOT NULL REFERENCES targets(id),environment_id TEXT REFERENCES node_environments(id),action TEXT NOT NULL,snapshot_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'DRAFT',expires_at TEXT NOT NULL,created_at TEXT NOT NULL);

CREATE INDEX node_environment_plan_recent ON node_environment_plans(host_id,created_at);

CREATE TABLE node_registries(id TEXT PRIMARY KEY,name TEXT NOT NULL,url TEXT NOT NULL UNIQUE,version INTEGER NOT NULL DEFAULT 1 CHECK(version>0),built_in INTEGER NOT NULL DEFAULT 0 CHECK(built_in IN (0,1)),created_at TEXT NOT NULL,updated_at TEXT NOT NULL);

CREATE TABLE "git_accounts"(id TEXT PRIMARY KEY,name TEXT NOT NULL,ssh_host TEXT NOT NULL,ssh_port INTEGER NOT NULL,ssh_user TEXT NOT NULL,author_name TEXT NOT NULL,author_email TEXT NOT NULL,credential_id TEXT,credential_revision INTEGER,host_public_key TEXT NOT NULL,key_fingerprint TEXT NOT NULL,version INTEGER NOT NULL DEFAULT 1,deleted_at TEXT NOT NULL DEFAULT '',created_at TEXT NOT NULL,updated_at TEXT NOT NULL,key_source TEXT NOT NULL DEFAULT 'OPS' CHECK(key_source IN ('OPS','TARGET')),host_id TEXT REFERENCES targets(id),system_account TEXT NOT NULL DEFAULT '',account_uid TEXT NOT NULL DEFAULT '',key_id TEXT NOT NULL DEFAULT '',key_path TEXT NOT NULL DEFAULT '',public_key TEXT NOT NULL DEFAULT '', auth_method TEXT NOT NULL DEFAULT 'SSH' CHECK(auth_method IN ('SSH','HTTPS')), login_username TEXT NOT NULL DEFAULT '', configured_version INTEGER NOT NULL DEFAULT 0,FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision),CHECK((key_source='OPS' AND credential_id IS NOT NULL AND credential_revision IS NOT NULL) OR (key_source='TARGET' AND credential_id IS NULL AND credential_revision IS NULL AND host_id IS NOT NULL AND system_account<>'' AND key_id<>'' AND key_path<>'')));

CREATE TABLE "git_repositories"(id TEXT PRIMARY KEY,host_id TEXT NOT NULL REFERENCES targets(id),account TEXT NOT NULL,account_uid TEXT NOT NULL,repo_path TEXT NOT NULL,profile_id TEXT NOT NULL REFERENCES "git_accounts"(id),change_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'PENDING',version INTEGER NOT NULL DEFAULT 1,observation_json TEXT NOT NULL DEFAULT '{}',error_code TEXT NOT NULL DEFAULT '',last_job_id TEXT NOT NULL DEFAULT '',created_at TEXT NOT NULL,updated_at TEXT NOT NULL);

CREATE UNIQUE INDEX git_repository_active ON git_repositories(host_id,repo_path) WHERE status<>'RELEASED';

CREATE TABLE command_templates (
 id TEXT PRIMARY KEY,
 recipe_key TEXT NOT NULL UNIQUE,
 draft_json TEXT NOT NULL,
 published_json TEXT NOT NULL DEFAULT '',
 revision INTEGER NOT NULL DEFAULT 0,
 version INTEGER NOT NULL DEFAULT 1,
 updated_at TEXT NOT NULL
, builtin INTEGER NOT NULL DEFAULT 0);

CREATE TABLE application_projects(id TEXT PRIMARY KEY,name TEXT NOT NULL COLLATE NOCASE UNIQUE,description TEXT NOT NULL DEFAULT '',version INTEGER NOT NULL DEFAULT 1,archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0,1)),created_at TEXT NOT NULL,updated_at TEXT NOT NULL, code TEXT NOT NULL DEFAULT '' COLLATE NOCASE, jenkins_url TEXT NOT NULL DEFAULT '');

CREATE TABLE application_repositories(id TEXT PRIMARY KEY,project_id TEXT NOT NULL REFERENCES application_projects(id),name TEXT NOT NULL,url TEXT NOT NULL DEFAULT '',git_account_id TEXT REFERENCES git_accounts(id),branch TEXT NOT NULL DEFAULT '',position INTEGER NOT NULL, jenkins_credential_id TEXT NOT NULL DEFAULT '',UNIQUE(project_id,id));

CREATE TABLE application_modules(id TEXT PRIMARY KEY,project_id TEXT NOT NULL REFERENCES application_projects(id),name TEXT NOT NULL,repository_id TEXT,directory TEXT NOT NULL DEFAULT '.',build_host_id TEXT REFERENCES targets(id),build_software_id TEXT REFERENCES software_instances(id),config_json TEXT NOT NULL,position INTEGER NOT NULL,UNIQUE(project_id,id),FOREIGN KEY(project_id,repository_id) REFERENCES application_repositories(project_id,id));

CREATE TABLE application_environments(id TEXT PRIMARY KEY,project_id TEXT NOT NULL REFERENCES application_projects(id),name TEXT NOT NULL,position INTEGER NOT NULL,UNIQUE(project_id,id));

CREATE INDEX application_repositories_account ON application_repositories(git_account_id);

CREATE INDEX application_modules_build_host ON application_modules(build_host_id);

CREATE INDEX application_modules_build_software ON application_modules(build_software_id);

CREATE INDEX application_projects_recent ON application_projects(updated_at DESC,id DESC);

CREATE UNIQUE INDEX application_projects_code ON application_projects(code);

CREATE TABLE "jobs"(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),kind TEXT NOT NULL CHECK(kind IN ('IMPORT','PUBLISH','ROLLBACK','PLUGIN_INSTALL','PLUGIN_REMOVE','SOFTWARE_ADOPT','SOFTWARE_START','SOFTWARE_STOP','SOFTWARE_UNMANAGE','SOFTWARE_INSTALL','SOFTWARE_CONFIGURE','FIREWALL_CHANGE','HOST_PREPARE','SOFTWARE_UNINSTALL','NODE_ENVIRONMENT_CHANGE','SOFTWARE_DOCKER_ACCESS','GIT_REPOSITORY_CHANGE','SOFTWARE_RESTART','SOFTWARE_RELOAD','SOFTWARE_PAUSE','SOFTWARE_UNPAUSE','SOFTWARE_OPERATION','SOFTWARE_RUNTIME_POLICY','APP_RUNTIME_POLICY','APP_START','APP_STOP','APP_RESTART')),target_id TEXT REFERENCES targets(id),instance_id TEXT REFERENCES instances(id),plan_id TEXT UNIQUE REFERENCES operation_plans(id),plugin_plan_id TEXT UNIQUE REFERENCES plugin_install_plans(id),release_id TEXT REFERENCES releases(id),idempotency_key TEXT NOT NULL,request_hash TEXT NOT NULL,status TEXT NOT NULL CHECK(status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','UNKNOWN')),phase TEXT NOT NULL,input_json TEXT NOT NULL,result_json TEXT NOT NULL DEFAULT '{}',error_code TEXT NOT NULL DEFAULT '',target_ack_pending INTEGER NOT NULL DEFAULT 0,trace_id TEXT NOT NULL,created_at TEXT NOT NULL,updated_at TEXT NOT NULL,software_plan_id TEXT UNIQUE REFERENCES software_install_plans(id),configuration_plan_id TEXT UNIQUE REFERENCES software_configuration_plans(id),firewall_plan_id TEXT UNIQUE REFERENCES firewall_plans(id),node_environment_plan_id TEXT UNIQUE REFERENCES node_environment_plans(id));

CREATE TABLE "operation_locks"(resource_key TEXT PRIMARY KEY,job_id TEXT NOT NULL REFERENCES "jobs"(id));

CREATE TABLE "git_repository_plans"(id TEXT PRIMARY KEY,actor_id TEXT NOT NULL REFERENCES admins(id),host_id TEXT NOT NULL REFERENCES targets(id),binding_id TEXT NOT NULL,snapshot_json TEXT NOT NULL,status TEXT NOT NULL DEFAULT 'DRAFT',expires_at TEXT NOT NULL,created_at TEXT NOT NULL,job_id TEXT UNIQUE REFERENCES "jobs"(id));

CREATE TABLE "software_management_state"(software_id TEXT PRIMARY KEY REFERENCES software_instances(id),template_id TEXT NOT NULL REFERENCES command_templates(id),template_revision INTEGER NOT NULL,definition_json TEXT NOT NULL,parameters_json TEXT NOT NULL DEFAULT '{}',credential_refs_json TEXT NOT NULL DEFAULT '{}',resources_json TEXT NOT NULL DEFAULT '[]',version INTEGER NOT NULL DEFAULT 1,last_job_id TEXT REFERENCES "jobs"(id),updated_at TEXT NOT NULL);

CREATE TABLE "software_management_credentials"(software_id TEXT NOT NULL REFERENCES "software_management_state"(software_id),credential_id TEXT NOT NULL,credential_revision INTEGER NOT NULL,PRIMARY KEY(software_id,credential_id,credential_revision),FOREIGN KEY(credential_id,credential_revision) REFERENCES credential_refs(id,revision));

CREATE INDEX jobs_recent ON jobs(created_at DESC,id DESC);

CREATE INDEX jobs_target ON jobs(target_id);

CREATE INDEX jobs_plugin_plan ON jobs(plugin_plan_id);

CREATE INDEX jobs_software_plan ON jobs(software_plan_id);

CREATE INDEX jobs_configuration_plan ON jobs(configuration_plan_id);

CREATE INDEX jobs_firewall_plan ON jobs(firewall_plan_id);

CREATE INDEX jobs_node_environment_plan ON jobs(node_environment_plan_id);

CREATE INDEX git_repository_plan_binding ON git_repository_plans(binding_id,created_at);

CREATE TABLE application_jenkins_monitors(
    project_id TEXT PRIMARY KEY REFERENCES application_projects(id) ON DELETE CASCADE,
    software_id TEXT NOT NULL REFERENCES software_instances(id),
    job_url TEXT NOT NULL,
    endpoint_identity TEXT NOT NULL,
    username TEXT NOT NULL,
    version INTEGER NOT NULL CHECK(version > 0),
    token_ciphertext BLOB NOT NULL
);

CREATE TABLE software_login_accounts(
    software_id TEXT NOT NULL REFERENCES software_instances(id),
    account_id TEXT NOT NULL,
    version INTEGER NOT NULL CHECK(version > 0),
    ciphertext BLOB NOT NULL,
    PRIMARY KEY(software_id,account_id)
);

CREATE TABLE application_qa_monitors(
    deployment_id TEXT PRIMARY KEY REFERENCES application_deployments(id) ON DELETE CASCADE,
    software_id TEXT NOT NULL REFERENCES software_instances(id),
    job_url TEXT NOT NULL,
    endpoint_identity TEXT NOT NULL,
    username TEXT NOT NULL,
    version INTEGER NOT NULL CHECK(version>0),
    token_ciphertext BLOB NOT NULL,
    UNIQUE(software_id,job_url)
);

CREATE TABLE application_jenkins_connections (
  project_id TEXT PRIMARY KEY REFERENCES application_projects(id) ON DELETE CASCADE,
  software_id TEXT NOT NULL REFERENCES software_instances(id),
  endpoint_identity TEXT NOT NULL, username TEXT NOT NULL,
  version INTEGER NOT NULL CHECK(version>0), token_ciphertext BLOB NOT NULL
, build_agent_label TEXT NOT NULL DEFAULT 'sfops-build'
 CHECK(length(build_agent_label) BETWEEN 1 AND 64 AND substr(build_agent_label,1,1) GLOB '[A-Za-z0-9]'
 AND build_agent_label NOT GLOB '*[^A-Za-z0-9_.-]*'));

CREATE TABLE "application_qa_requests" (
  deployment_id TEXT REFERENCES application_deployments(id) ON DELETE CASCADE,
  module_id TEXT REFERENCES application_modules(id) ON DELETE CASCADE,
  scope_id TEXT GENERATED ALWAYS AS (COALESCE('env/'||deployment_id,'module/'||module_id)) STORED,
  request_id TEXT NOT NULL, monitor_version INTEGER NOT NULL, queue_id INTEGER NOT NULL DEFAULT 0,
  CHECK((deployment_id IS NULL)<>(module_id IS NULL)), UNIQUE(scope_id,request_id)
);

CREATE TRIGGER application_qa_clear_old_requests AFTER DELETE ON application_qa_monitors BEGIN
  DELETE FROM application_qa_requests WHERE deployment_id=OLD.deployment_id;
END;

CREATE TABLE project_deployment_plans (
 token_hash TEXT PRIMARY KEY, actor_id TEXT NOT NULL REFERENCES admins(id),
 deployment_id TEXT NOT NULL REFERENCES application_deployments(id) ON DELETE CASCADE,
 snapshot_json TEXT NOT NULL, expires_at TEXT NOT NULL,
 job_id TEXT REFERENCES project_deployment_jobs(id)
);

CREATE INDEX project_deployment_plan_expiry ON project_deployment_plans(expires_at);

CREATE TABLE project_deployment_running (
 deployment_id TEXT PRIMARY KEY REFERENCES application_deployments(id),
 current_id TEXT NOT NULL REFERENCES project_deployment_jobs(id),
 previous_id TEXT REFERENCES project_deployment_jobs(id)
);

CREATE TABLE "project_deployment_jobs" (
 id TEXT PRIMARY KEY,
 deployment_id TEXT REFERENCES application_deployments(id) ON DELETE SET NULL,
 target_id TEXT REFERENCES targets(id) ON DELETE SET NULL,
 actor_id TEXT NOT NULL REFERENCES admins(id),
 action TEXT NOT NULL CHECK(action IN ('DEPLOY','ROLLBACK','VERIFY','DECOMMISSION')),
 status TEXT NOT NULL CHECK(status IN ('QUEUED','RUNNING','UNKNOWN','SUCCEEDED','FAILED')),
 phase TEXT NOT NULL, error_code TEXT NOT NULL DEFAULT '',
 health TEXT NOT NULL DEFAULT '',
 host_name TEXT NOT NULL, subject_name TEXT NOT NULL,
 build_number INTEGER NOT NULL, commit_id TEXT NOT NULL,
 release_id TEXT NOT NULL, baseline_id TEXT NOT NULL,
 snapshot_json TEXT NOT NULL, trace_id TEXT NOT NULL,
 execution_log TEXT NOT NULL DEFAULT '',
 created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);

CREATE INDEX project_deployment_jobs_latest ON project_deployment_jobs(deployment_id,created_at DESC,id DESC);

CREATE INDEX project_deployment_jobs_recent ON project_deployment_jobs(created_at DESC,id DESC);

CREATE UNIQUE INDEX project_deployment_job_lock ON project_deployment_jobs(deployment_id)
 WHERE status IN ('QUEUED','RUNNING','UNKNOWN') AND action<>'VERIFY';

CREATE UNIQUE INDEX project_deployment_host_lock ON project_deployment_jobs(target_id)
 WHERE status IN ('QUEUED','RUNNING','UNKNOWN') AND action<>'VERIFY';

CREATE UNIQUE INDEX project_deployment_verify_lock ON project_deployment_jobs(deployment_id)
 WHERE status IN ('QUEUED','RUNNING') AND action='VERIFY';

CREATE TRIGGER project_deployment_legacy_lock BEFORE INSERT ON operation_locks
 WHEN EXISTS(SELECT 1 FROM project_deployment_jobs WHERE 'target:'||target_id=NEW.resource_key
 AND status IN ('QUEUED','RUNNING','UNKNOWN') AND action<>'VERIFY')
 BEGIN SELECT RAISE(ABORT,'PROJECT_DEPLOYMENT_HOST_BUSY'); END;

CREATE TABLE "application_deployments"(
 id TEXT PRIMARY KEY,
 project_id TEXT NOT NULL REFERENCES application_projects(id),
 environment_id TEXT NOT NULL,
 module_id TEXT NOT NULL,
 host_id TEXT REFERENCES targets(id),
 runtime_software_id TEXT REFERENCES software_instances(id),
 config_json TEXT NOT NULL,
 position INTEGER NOT NULL,
 FOREIGN KEY(project_id,environment_id) REFERENCES application_environments(project_id,id),
 FOREIGN KEY(project_id,module_id) REFERENCES application_modules(project_id,id)
);

CREATE UNIQUE INDEX application_deployments_module_host ON application_deployments(environment_id,module_id,coalesce(host_id,''));

CREATE INDEX application_deployments_runtime_software ON application_deployments(runtime_software_id);

CREATE INDEX application_deployments_host ON application_deployments(host_id);

CREATE TRIGGER application_qa_scope_changed AFTER UPDATE OF project_id,environment_id,module_id,host_id ON application_deployments
 WHEN OLD.project_id IS NOT NEW.project_id OR OLD.environment_id IS NOT NEW.environment_id
 OR OLD.module_id IS NOT NEW.module_id OR OLD.host_id IS NOT NEW.host_id
 BEGIN DELETE FROM application_qa_monitors WHERE deployment_id=NEW.id; END;

CREATE TRIGGER project_deployment_guard_delete BEFORE DELETE ON application_deployments
 WHEN EXISTS(SELECT 1 FROM project_deployment_running WHERE deployment_id=OLD.id)
 OR EXISTS(SELECT 1 FROM project_deployment_jobs WHERE deployment_id=OLD.id AND status IN ('QUEUED','RUNNING','UNKNOWN'))
 BEGIN SELECT RAISE(ABORT,'PROJECT_DEPLOYMENT_IN_USE'); END;

CREATE TRIGGER project_deployment_guard_binding BEFORE UPDATE ON application_deployments
 WHEN (NEW.host_id IS NOT OLD.host_id OR NEW.module_id IS NOT OLD.module_id OR NEW.environment_id IS NOT OLD.environment_id
 OR coalesce(json_extract(NEW.config_json,'$.deployMode'),'')<>coalesce(json_extract(OLD.config_json,'$.deployMode'),'')
 OR coalesce(json_extract(NEW.config_json,'$.managedInstanceId'),'')<>coalesce(json_extract(OLD.config_json,'$.managedInstanceId'),''))
 AND (EXISTS(SELECT 1 FROM project_deployment_running WHERE deployment_id=OLD.id)
 OR EXISTS(SELECT 1 FROM project_deployment_jobs WHERE deployment_id=OLD.id AND status IN ('QUEUED','RUNNING','UNKNOWN')))
 BEGIN SELECT RAISE(ABORT,'PROJECT_DEPLOYMENT_IN_USE'); END;

CREATE TRIGGER project_deployment_guard_target BEFORE UPDATE OF address,kind,install_root ON targets
 WHEN (NEW.address IS NOT OLD.address OR NEW.kind IS NOT OLD.kind OR NEW.install_root IS NOT OLD.install_root)
 AND (EXISTS(SELECT 1 FROM project_deployment_running p JOIN application_deployments d ON d.id=p.deployment_id WHERE d.host_id=OLD.id)
 OR EXISTS(SELECT 1 FROM project_deployment_jobs WHERE target_id=OLD.id AND status IN ('QUEUED','RUNNING','UNKNOWN')))
 BEGIN SELECT RAISE(ABORT,'PROJECT_DEPLOYMENT_IN_USE'); END;

INSERT INTO node_registries(id,name,url,built_in,created_at,updated_at) VALUES
('63ae6644-727c-4c96-9ff5-f207cc79ee15','npm 官方','https://registry.npmjs.org/',1,strftime('%Y-%m-%dT%H:%M:%SZ','now'),strftime('%Y-%m-%dT%H:%M:%SZ','now')),
('5bdc52a7-1ed0-4fa0-a64f-a997dfdf8ff6','npmmirror','https://registry.npmmirror.com/',0,strftime('%Y-%m-%dT%H:%M:%SZ','now'),strftime('%Y-%m-%dT%H:%M:%SZ','now'));
