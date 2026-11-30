package controller

import (
	"crypto/sha256"
	"database/sql"
	_ "embed"
	"encoding/hex"
	"errors"
	"fmt"
	"strings"

	"github.com/google/uuid"
)

//go:embed schema_current.sql
var currentSchema string

// Both digests are from SQLite after running the original migrations through v36.
const (
	currentCatalogDigest      = "4c99ab2edee92a97b44c6c1ed301b691905f7c9987cdd5e29eec648b699f673c"
	historicalV36LedgerDigest = "eeedb88b6e62d9356fa0d67870139521c8789706184e20300fdb763c029e7218"
	historicalV36LedgerSize   = 36
)

func prepareCurrentSchema(db *sql.DB, version int) error {
	switch {
	case version == 0:
		var objects int
		err := db.QueryRow("SELECT count(*) FROM sqlite_master WHERE substr(name,1,7)<>'sqlite_'").Scan(&objects)
		if err != nil {
			return err
		}
		if objects != 0 {
			return errors.New("SCHEMA_UNKNOWN: 非空数据库未登记版本，拒绝重建")
		}
		return installCurrentSchema(db, currentSchema)
	case version == SchemaVersion:
		return verifyCurrentSchema(db)
	case version > 0 && version < SchemaVersion:
		return fmt.Errorf("SCHEMA_OFFLINE_UPGRADE_REQUIRED: 数据库 %d，请在副本使用对应版本转换至 %d", version, SchemaVersion)
	default:
		return fmt.Errorf("SCHEMA_UNKNOWN: 无法识别数据库版本 %d", version)
	}
}

func installCurrentSchema(db *sql.DB, ddl string) error {
	tx, err := db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.Exec(ddl); err != nil {
		return fmt.Errorf("SCHEMA_INSTALL_FAILED: %w", err)
	}
	now := Now()
	if _, err = tx.Exec("INSERT INTO controller_state(id,controller_id,name,created_at) VALUES(1,?,?,?)",
		uuid.NewString(), "StreamFusion Ops", now); err != nil {
		return err
	}
	if _, err = tx.Exec("INSERT INTO schema_migrations(version,checksum,release,created_at) VALUES(?,?,?,?)",
		SchemaVersion, hashToken(ddl), Version, now); err != nil {
		return err
	}
	if _, err = tx.Exec(fmt.Sprintf("PRAGMA user_version=%d", SchemaVersion)); err != nil {
		return err
	}
	return tx.Commit()
}

func verifyCurrentSchema(db *sql.DB) error {
	rows, err := db.Query("SELECT type,name,tbl_name,trim(sql) FROM sqlite_master WHERE sql IS NOT NULL AND substr(name,1,7)<>'sqlite_' ORDER BY type,name")
	if err != nil {
		return err
	}
	digest := sha256.New()
	for rows.Next() {
		var kind, name, table, ddl string
		if err := rows.Scan(&kind, &name, &table, &ddl); err != nil {
			rows.Close()
			return err
		}
		fmt.Fprintf(digest, "%s\x00%s\x00%s\x00%s\x00", kind, name, table, ddl)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return err
	}
	rows.Close()
	if hex.EncodeToString(digest.Sum(nil)) != currentCatalogDigest {
		return errors.New("SCHEMA_MISMATCH: 表、索引或触发器结构与当前版本不匹配")
	}

	ledger, err := db.Query("SELECT version,checksum,release,created_at FROM schema_migrations ORDER BY version")
	if err != nil {
		return err
	}
	defer ledger.Close()
	ledgerDigest := sha256.New()
	var entries, version int
	var checksum string
	for ledger.Next() {
		var release, created string
		if err := ledger.Scan(&version, &checksum, &release, &created); err != nil {
			return err
		}
		if strings.TrimSpace(release) == "" || strings.TrimSpace(created) == "" {
			return errors.New("SCHEMA_MISMATCH: 安装记录不完整")
		}
		entries++
		fmt.Fprintf(ledgerDigest, "%d\x00%s\x00", version, checksum)
	}
	if err := ledger.Err(); err != nil {
		return err
	}
	if entries == 1 && version == SchemaVersion && checksum == hashToken(currentSchema) {
		return nil
	}
	if entries == historicalV36LedgerSize && hex.EncodeToString(ledgerDigest.Sum(nil)) == historicalV36LedgerDigest {
		return nil
	}
	return errors.New("SCHEMA_MISMATCH: 安装记录不匹配")
}
