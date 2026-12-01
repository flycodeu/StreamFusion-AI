
ALTER TABLE application_projects ADD COLUMN jenkins_url TEXT NOT NULL DEFAULT '';
PRAGMA user_version=28;
