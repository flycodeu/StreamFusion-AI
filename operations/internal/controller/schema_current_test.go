package controller

import (
	"database/sql"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestCurrentBaselineAndHistoricalV36OpenWithIdenticalCatalogAndSeeds(t *testing.T) {
	for _, open := range []func(string) (*Store, error){Open, openHistoricalCopy} {
		dir := t.TempDir()
		created, err := open(dir)
		if err != nil {
			t.Fatal(err)
		}
		id := created.controllerID()
		created.Close()
		reopened, err := Open(dir)
		if err != nil {
			t.Fatal(err)
		}
		if !storeHasIdentityAndValidSchema(t, reopened, id) {
			t.Fatal("identity or schema changed")
		}
		reopened.Close()
	}
}

func storeHasIdentityAndValidSchema(t *testing.T, store *Store, id string) bool {
	t.Helper()
	if store.controllerID() != id || id == "" {
		return false
	}
	if err := verifyCurrentSchema(store.DB); err != nil {
		t.Fatal(err)
	}
	var integrity string
	if err := store.DB.QueryRow("PRAGMA integrity_check").Scan(&integrity); err != nil || integrity != "ok" {
		t.Fatalf("integrity=%s err=%v", integrity, err)
	}
	rows, err := store.DB.Query("PRAGMA foreign_key_check")
	if err != nil {
		t.Fatal(err)
	}
	if rows.Next() || rows.Err() != nil {
		rows.Close()
		t.Fatal("foreign key check failed")
	}
	rows.Close()

	for query, want := range map[string]int{
		"SELECT count(*) FROM sqlite_master WHERE type='table' AND substr(name,1,7)<>'sqlite_'": 56,
		"SELECT count(*) FROM sqlite_master WHERE type='index' AND sql IS NOT NULL":             41,
		"SELECT count(*) FROM sqlite_master WHERE type='trigger'":                               6,
		"SELECT count(*) FROM node_registries":                                                  2,
		"SELECT count(*) FROM command_templates":                                                61,
	} {
		var actual int
		if err := store.DB.QueryRow(query).Scan(&actual); err != nil || actual != want {
			t.Errorf("%s = %d want %d: %v", query, actual, want, err)
		}
	}
	return true
}

func TestCurrentBaselineLedgerFailureLeavesEmptyDatabaseForRetry(t *testing.T) {
	db, err := sql.Open("sqlite", filepath.Join(t.TempDir(), "fixture.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	db.SetMaxOpenConns(1)
	ddl := currentSchema + "CREATE TRIGGER reject_ledger BEFORE INSERT ON schema_migrations " +
		"BEGIN SELECT RAISE(ABORT, 'reject fixture ledger write'); END;"
	if err := installCurrentSchema(db, ddl); err == nil || !strings.Contains(err.Error(), "reject fixture ledger write") {
		t.Fatalf("expected ledger failure, got %v", err)
	}
	var version, objects int
	if err := db.QueryRow("PRAGMA user_version").Scan(&version); err != nil || version != 0 {
		t.Fatalf("version=%d: %v", version, err)
	}
	if err := db.QueryRow("SELECT count(*) FROM sqlite_master").Scan(&objects); err != nil || objects != 0 {
		t.Fatalf("objects=%d: %v", objects, err)
	}
	if err := prepareCurrentSchema(db, 0); err != nil {
		t.Fatal(err)
	}
	if err := verifyCurrentSchema(db); err != nil {
		t.Fatal(err)
	}
}

func TestCurrentOpenRejectsAlteredCatalogAndLedger(t *testing.T) {
	for _, fixture := range []string{
		"DROP INDEX sessions_expiry",
		"UPDATE schema_migrations SET checksum='unknown'",
		"PRAGMA user_version=0",
		"PRAGMA user_version=37",
	} {
		t.Run(fixture, func(t *testing.T) {
			dir := t.TempDir()
			store, err := Open(dir)
			if err != nil {
				t.Fatal(err)
			}
			if _, err := store.DB.Exec(fixture); err != nil {
				t.Fatal(err)
			}
			store.Close()
			bad, err := Open(dir)
			if bad != nil {
				bad.Close()
			}
			if err == nil || !strings.HasPrefix(err.Error(), "SCHEMA_") {
				t.Fatalf("expected schema refusal, got %v", err)
			}
		})
	}
}

func TestCurrentRestorePreservesHistoricalV36ProjectHostAndCredential(t *testing.T) {
	store, browser := setupHistorical(t)
	browser.login()
	host := dataOf(t, browser.call("POST", "/hosts", map[string]string{"name": "Restore host", "kind": "LOCAL"}, 201))
	credential := dataOf(t, browser.call("POST", "/credentials", map[string]string{"name": "Restore credential", "kind": "TOKEN", "secret": "isolated-fixture-token"}, 201))
	draft := projectDraft28("historical-restore")
	draft.Environments[0].Deployments[0].HostID = host["id"].(string)
	project := applicationResponse(t, browser.call("POST", "/application-projects", draft, 200))
	root := t.TempDir()
	archive, key := filepath.Join(root, "backup.tar.gz"), filepath.Join(root, "recovery.key")
	if err := store.BackupTo(archive); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(key, store.Key, 0600); err != nil {
		t.Fatal(err)
	}
	dest := filepath.Join(root, "restored")
	if err := Restore(archive, key, dest); err != nil {
		t.Fatal(err)
	}
	restored, err := Open(dest)
	if err != nil {
		t.Fatal(err)
	}
	defer restored.Close()
	var hostID string
	if err := restored.DB.QueryRow("SELECT host_id FROM application_deployments WHERE project_id=?", project.ID).Scan(&hostID); err != nil || hostID != host["id"] {
		t.Fatalf("restored project and host association: %s, %v", hostID, err)
	}
	secret, err := restored.openCredentialByIDRev(credential["id"].(string), "1")
	defer clear(secret)
	if restored.controllerID() != store.controllerID() || err != nil || string(secret) != "isolated-fixture-token" {
		t.Fatalf("restored controller identity or credential did not match: %v", err)
	}
}
