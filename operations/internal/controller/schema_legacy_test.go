package controller

import (
	"database/sql"
	_ "embed"
	"errors"
	"fmt"
	"path/filepath"
	"time"

	"github.com/google/uuid"
)

//go:embed testdata/schema/v1.sql
var schema string

// Historical migrations are exercised on isolated fixtures.
func prepareHistoricalSchema(db *sql.DB, version int) error {
	var err error
	if version == 0 {
		var tables int
		if err = db.QueryRow("SELECT count(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").Scan(&tables); err != nil {
			return err
		}
		if tables != 0 {
			return errors.New("SCHEMA_UNKNOWN: 非空数据库未登记版本，拒绝重建")
		}
		tx, e := db.Begin()
		if e != nil {
			return e
		}
		defer tx.Rollback()
		if _, e = tx.Exec(schema); e != nil {
			return e
		}
		if _, e = tx.Exec("INSERT INTO controller_state(id,controller_id,name,created_at) VALUES(1,?,?,?)", uuid.NewString(), "StreamFusion Ops", Now()); e != nil {
			return e
		}
		if _, e = tx.Exec("INSERT INTO schema_migrations VALUES(1,?,?,?)", hashToken(schema), Version, Now()); e != nil {
			return e
		}
		if _, e = tx.Exec("PRAGMA user_version=1"); e != nil {
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	var checksum string
	if err = db.QueryRow("SELECT checksum FROM schema_migrations WHERE version=1").Scan(&checksum); err != nil || checksum != hashToken(schema) {
		return errors.New("SCHEMA_MISMATCH: 迁移摘要不匹配")
	}
	return nil
}

func (s *Store) upgradeHistoricalSchema(version int) error {
	var err error
	var checksum string
	if version == 1 {
		backupPath := filepath.Join(s.Dir, "before-schema-2-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 1 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV2); e != nil {
			tx.Rollback()
			return e
		}
		if _, e = tx.Exec("INSERT INTO schema_migrations VALUES(2,?,?,?)", hashToken(schemaV2), Version, Now()); e != nil {
			tx.Rollback()
			return e
		}
		if _, e = tx.Exec("PRAGMA user_version=2"); e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=2").Scan(&checksum); err != nil || checksum != hashToken(schemaV2) {
		return errors.New("SCHEMA_MISMATCH: 迁移2摘要不匹配")
	}
	if version > 0 && version <= 2 {
		backupPath := filepath.Join(s.Dir, "before-schema-3-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 2 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV3); e != nil {
			tx.Rollback()
			return e
		}
		if _, e = tx.Exec("INSERT INTO schema_migrations VALUES(3,?,?,?)", hashToken(schemaV3), Version, Now()); e != nil {
			tx.Rollback()
			return e
		}
		if _, e = tx.Exec("PRAGMA user_version=3"); e != nil {
			tx.Rollback()
			return e
		}
		foreignKeys, e := tx.Query("PRAGMA foreign_key_check")
		if e != nil {
			tx.Rollback()
			return e
		}
		broken := foreignKeys.Next()
		e = foreignKeys.Err()
		foreignKeys.Close()
		if broken || e != nil {
			tx.Rollback()
			return errors.New("SCHEMA_FOREIGN_KEY_INVALID")
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=3").Scan(&checksum); err != nil || checksum != hashToken(schemaV3) {
		return errors.New("SCHEMA_MISMATCH: 迁移3摘要不匹配")
	}
	if version > 0 && version <= 3 {
		backupPath := filepath.Join(s.Dir, "before-schema-4-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 3 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV4); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(4,?,?,?)", hashToken(schemaV4), Version, Now())
		}
		if e == nil {
			_, e = tx.Exec("PRAGMA user_version=4")
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=4").Scan(&checksum); err != nil || checksum != hashToken(schemaV4) {
		return errors.New("SCHEMA_MISMATCH: 迁移4摘要不匹配")
	}
	if version > 0 && version <= 4 {
		backupPath := filepath.Join(s.Dir, "before-schema-5-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 4 {
		// SQLite cannot widen an existing CHECK constraint in place. Disable
		// foreign-key actions only for this transaction, then verify all links.
		if _, err = s.DB.Exec("PRAGMA foreign_keys=OFF"); err != nil {
			return err
		}
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV5); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(5,?,?,?)", hashToken(schemaV5), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
		if _, err = s.DB.Exec("PRAGMA foreign_keys=ON"); err != nil {
			return err
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=5").Scan(&checksum); err != nil || checksum != hashToken(schemaV5) {
		return errors.New("SCHEMA_MISMATCH: 迁移5摘要不匹配")
	}
	if version > 0 && version <= 5 {
		backupPath := filepath.Join(s.Dir, "before-schema-6-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 5 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV6); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(6,?,?,?)", hashToken(schemaV6), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=6").Scan(&checksum); err != nil || checksum != hashToken(schemaV6) {
		return errors.New("SCHEMA_MISMATCH: 迁移6摘要不匹配")
	}
	if version > 0 && version <= 6 {
		backupPath := filepath.Join(s.Dir, "before-schema-7-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 6 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV7); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(7,?,?,?)", hashToken(schemaV7), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=7").Scan(&checksum); err != nil || checksum != hashToken(schemaV7) {
		return errors.New("SCHEMA_MISMATCH: 迁移7摘要不匹配")
	}
	if version > 0 && version <= 7 {
		backupPath := filepath.Join(s.Dir, "before-schema-8-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 7 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV8); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(8,?,?,?)", hashToken(schemaV8), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=8").Scan(&checksum); err != nil || checksum != hashToken(schemaV8) {
		return errors.New("SCHEMA_MISMATCH: 迁移8摘要不匹配")
	}
	if version > 0 && version <= 8 {
		backupPath := filepath.Join(s.Dir, "before-schema-9-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 8 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV9); e == nil {
			e = migrateObservationIdentities(tx)
		}
		if e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(9,?,?,?)", hashToken(schemaV9), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=9").Scan(&checksum); err != nil || checksum != hashToken(schemaV9) {
		return errors.New("SCHEMA_MISMATCH: 迁移9摘要不匹配")
	}
	if version > 0 && version <= 9 {
		backupPath := filepath.Join(s.Dir, "before-schema-10-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 9 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV10); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(10,?,?,?)", hashToken(schemaV10), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=10").Scan(&checksum); err != nil || checksum != hashToken(schemaV10) {
		return errors.New("SCHEMA_MISMATCH: 迁移10摘要不匹配")
	}
	if version > 0 && version <= 10 {
		backupPath := filepath.Join(s.Dir, "before-schema-11-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 10 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV11); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(11,?,?,?)", hashToken(schemaV11), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=11").Scan(&checksum); err != nil || checksum != hashToken(schemaV11) {
		return errors.New("SCHEMA_MISMATCH: 迁移11摘要不匹配")
	}
	if version > 0 && version <= 11 {
		backupPath := filepath.Join(s.Dir, "before-schema-12-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 11 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV12); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(12,?,?,?)", hashToken(schemaV12), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=12").Scan(&checksum); err != nil || checksum != hashToken(schemaV12) {
		return errors.New("SCHEMA_MISMATCH: 迁移12摘要不匹配")
	}
	if version > 0 && version <= 12 {
		backupPath := filepath.Join(s.Dir, "before-schema-13-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 12 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV13); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(13,?,?,?)", hashToken(schemaV13), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=13").Scan(&checksum); err != nil || checksum != hashToken(schemaV13) {
		return errors.New("SCHEMA_MISMATCH: 迁移13摘要不匹配")
	}
	if version > 0 && version <= 13 {
		backupPath := filepath.Join(s.Dir, "before-schema-14-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 13 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV14); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(14,?,?,?)", hashToken(schemaV14), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=14").Scan(&checksum); err != nil || checksum != hashToken(schemaV14) {
		return errors.New("SCHEMA_MISMATCH: 迁移14摘要不匹配")
	}
	if version > 0 && version <= 14 {
		backupPath := filepath.Join(s.Dir, "before-schema-15-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 14 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV15); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(15,?,?,?)", hashToken(schemaV15), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=15").Scan(&checksum); err != nil || checksum != hashToken(schemaV15) {
		return errors.New("SCHEMA_MISMATCH: 迁移15摘要不匹配")
	}
	if version > 0 && version <= 15 {
		backupPath := filepath.Join(s.Dir, "before-schema-16-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 15 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV16); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(16,?,?,?)", hashToken(schemaV16), Version, Now())
		}
		if e == nil {
			rows, checkErr := tx.Query("PRAGMA foreign_key_check")
			if checkErr != nil {
				e = checkErr
			} else {
				if rows.Next() {
					e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
				} else {
					e = rows.Err()
				}
				rows.Close()
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=16").Scan(&checksum); err != nil || checksum != hashToken(schemaV16) {
		return errors.New("SCHEMA_MISMATCH: 迁移16摘要不匹配")
	}
	if version > 0 && version <= 16 {
		backupPath := filepath.Join(s.Dir, "before-schema-17-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 16 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV17); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(17,?,?,?)", hashToken(schemaV17), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=17").Scan(&checksum); err != nil || checksum != hashToken(schemaV17) {
		return errors.New("SCHEMA_MISMATCH: 迁移17摘要不匹配")
	}
	if version > 0 && version <= 17 {
		backupPath := filepath.Join(s.Dir, "before-schema-18-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 17 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV18); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(18,?,?,?)", hashToken(schemaV18), Version, Now())
		}
		if e == nil {
			var count int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&count)
			if e == nil && count != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=18").Scan(&checksum); err != nil || checksum != hashToken(schemaV18) {
		return errors.New("SCHEMA_MISMATCH: 迁移18摘要不匹配")
	}
	if version > 0 && version <= 18 {
		backupPath := filepath.Join(s.Dir, "before-schema-19-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 18 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV19); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(19,?,?,?)", hashToken(schemaV19), Version, Now())
		}
		if e == nil {
			var count int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&count)
			if e == nil && count != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=19").Scan(&checksum); err != nil || checksum != hashToken(schemaV19) {
		return errors.New("SCHEMA_MISMATCH: 迁移19摘要不匹配")
	}
	if version > 0 && version <= 19 {
		backupPath := filepath.Join(s.Dir, "before-schema-20-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 19 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV20); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(20,?,?,?)", hashToken(schemaV20), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=20").Scan(&checksum); err != nil || checksum != hashToken(schemaV20) {
		return errors.New("SCHEMA_MISMATCH: 迁移20摘要不匹配")
	}
	if version > 0 && version <= 20 {
		backupPath := filepath.Join(s.Dir, "before-schema-21-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 20 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV21); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(21,?,?,?)", hashToken(schemaV21), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=21").Scan(&checksum); err != nil || checksum != hashToken(schemaV21) {
		return errors.New("SCHEMA_MISMATCH: 迁移21摘要不匹配")
	}
	if version > 0 && version <= 21 {
		backupPath := filepath.Join(s.Dir, "before-schema-22-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 21 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV22); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(22,?,?,?)", hashToken(schemaV22), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=22").Scan(&checksum); err != nil || checksum != hashToken(schemaV22) {
		return errors.New("SCHEMA_MISMATCH: 迁移22摘要不匹配")
	}
	if version > 0 && version <= 22 {
		backupPath := filepath.Join(s.Dir, "before-schema-23-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 22 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if e = migrateCommandFlows(tx); e == nil {
			_, e = tx.Exec(schemaV23)
		}
		if e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(23,?,?,?)", hashToken(schemaV23), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=23").Scan(&checksum); err != nil || checksum != hashToken(schemaV23) {
		return errors.New("SCHEMA_MISMATCH: 迁移23摘要不匹配")
	}
	if version > 0 && version <= 23 {
		backupPath := filepath.Join(s.Dir, "before-schema-24-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 23 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV24); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(24,?,?,?)", hashToken(schemaV24), Version, Now())
		}
		if e == nil {
			var invalid int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&invalid)
			if e == nil && invalid != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=24").Scan(&checksum); err != nil || checksum != hashToken(schemaV24) {
		return errors.New("SCHEMA_MISMATCH: 迁移24摘要不匹配")
	}
	if version > 0 && version <= 24 {
		backupPath := filepath.Join(s.Dir, "before-schema-25-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 24 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV25); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(25,?,?,?)", hashToken(schemaV25), Version, Now())
		}
		if e == nil {
			var invalid int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&invalid)
			if e == nil && invalid != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=25").Scan(&checksum); err != nil || checksum != hashToken(schemaV25) {
		return errors.New("SCHEMA_MISMATCH: 迁移25摘要不匹配")
	}
	if version > 0 && version <= 25 {
		backupPath := filepath.Join(s.Dir, "before-schema-26-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 25 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV26); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(26,?,?,?)", hashToken(schemaV26), Version, Now())
		}
		if e == nil {
			var invalid int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&invalid)
			if e == nil && invalid != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=26").Scan(&checksum); err != nil || checksum != hashToken(schemaV26) {
		return errors.New("SCHEMA_MISMATCH: 迁移26摘要不匹配")
	}
	if version > 0 && version <= 26 {
		backupPath := filepath.Join(s.Dir, "before-schema-27-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 26 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV27); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(27,?,?,?)", hashToken(schemaV27), Version, Now())
		}
		if e == nil {
			var invalid int
			e = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&invalid)
			if e == nil && invalid != 0 {
				e = errors.New("SCHEMA_FOREIGN_KEY_INVALID")
			}
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=27").Scan(&checksum); err != nil || checksum != hashToken(schemaV27) {
		return errors.New("SCHEMA_MISMATCH: 迁移27摘要不匹配")
	}
	if version > 0 && version <= 27 {
		backupPath := filepath.Join(s.Dir, "before-schema-28-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 27 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV28); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(28,?,?,?)", hashToken(schemaV28), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=28").Scan(&checksum); err != nil || checksum != hashToken(schemaV28) {
		return errors.New("SCHEMA_MISMATCH: 迁移28摘要不匹配")
	}
	if version > 0 && version <= 28 {
		backupPath := filepath.Join(s.Dir, "before-schema-29-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 28 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV29); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(29,?,?,?)", hashToken(schemaV29), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=29").Scan(&checksum); err != nil || checksum != hashToken(schemaV29) {
		return errors.New("SCHEMA_MISMATCH: 迁移29摘要不匹配")
	}
	if version > 0 && version <= 29 {
		backupPath := filepath.Join(s.Dir, "before-schema-30-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 29 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV30); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(30,?,?,?)", hashToken(schemaV30), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=30").Scan(&checksum); err != nil || checksum != hashToken(schemaV30) {
		return errors.New("SCHEMA_MISMATCH: 迁移30摘要不匹配")
	}
	if err = s.verifyJenkinsMonitors(false); err != nil {
		return err
	}
	if version > 0 && version <= 30 {
		backupPath := filepath.Join(s.Dir, "before-schema-31-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 30 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV31); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(31,?,?,?)", hashToken(schemaV31), Version, Now())
		}
		if e == nil {
			e = s.verifySoftwareLoginAccounts(tx)
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	} else if err = s.verifySoftwareLoginAccounts(s.DB); err != nil {
		return err
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=31").Scan(&checksum); err != nil || checksum != hashToken(schemaV31) {
		return errors.New("SCHEMA_MISMATCH: 迁移31摘要不匹配")
	}
	if version > 0 && version <= 31 {
		backupPath := filepath.Join(s.Dir, "before-schema-32-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 31 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV32); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(32,?,?,?)", hashToken(schemaV32), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=32").Scan(&checksum); err != nil || checksum != hashToken(schemaV32) {
		return errors.New("SCHEMA_MISMATCH: 迁移32摘要不匹配")
	}
	if err = s.verifyJenkinsMonitors(true); err != nil {
		return err
	}
	if version > 0 && version <= 32 {
		backupPath := filepath.Join(s.Dir, "before-schema-33-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version <= 32 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV33); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(33,?,?,?)", hashToken(schemaV33), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=33").Scan(&checksum); err != nil || checksum != hashToken(schemaV33) {
		return errors.New("SCHEMA_MISMATCH: 迁移33摘要不匹配")
	}
	if err = s.verifyProjectJenkinsTokens(); err != nil {
		return err
	}
	if version > 0 && version < 34 {
		backupPath := filepath.Join(s.Dir, "before-schema-34-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version < 34 {
		tx, e := s.DB.Begin()
		if e != nil {
			return e
		}
		if _, e = tx.Exec(schemaV34); e == nil {
			_, e = tx.Exec("INSERT INTO schema_migrations VALUES(34,?,?,?)", hashToken(schemaV34), Version, Now())
		}
		if e != nil {
			tx.Rollback()
			return e
		}
		if e = tx.Commit(); e != nil {
			return e
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=34").Scan(&checksum); err != nil || checksum != hashToken(schemaV34) {
		return errors.New("SCHEMA_MISMATCH: 迁移34摘要不匹配")
	}
	if version > 0 && version < 35 {
		backupPath := filepath.Join(s.Dir, "before-schema-35-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version < 35 {
		if err = s.migrateProjectDeployments(); err != nil {
			return err
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=35").Scan(&checksum); err != nil || checksum != hashToken(schemaV35) {
		return errors.New("SCHEMA_MISMATCH: 迁移35摘要不匹配")
	}
	if version > 0 && version < 36 {
		backupPath := filepath.Join(s.Dir, "before-schema-36-"+time.Now().UTC().Format("20060102T150405.000000000")+".tar.gz")
		if err = s.BackupTo(backupPath); err != nil {
			return fmt.Errorf("SCHEMA_BACKUP_FAILED: %w", err)
		}
	}
	if version < 36 {
		if err = s.migrateAlgorithmHostBindings(); err != nil {
			return err
		}
	}
	if err = s.DB.QueryRow("SELECT checksum FROM schema_migrations WHERE version=36").Scan(&checksum); err != nil || checksum != hashToken(schemaV36) {
		return errors.New("SCHEMA_MISMATCH: 迁移36摘要不匹配")
	}
	return nil
}
