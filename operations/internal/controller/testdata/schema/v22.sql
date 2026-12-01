
ALTER TABLE command_templates ADD COLUMN builtin INTEGER NOT NULL DEFAULT 0;
PRAGMA user_version=22;
