package controller

import (
	"errors"
	"fmt"
)

func (s *Store) migrateAlgorithmHostBindings() (err error) {
	if _, err = s.DB.Exec("PRAGMA foreign_keys=OFF"); err != nil {
		return err
	}
	defer func() {
		_, enableErr := s.DB.Exec("PRAGMA foreign_keys=ON")
		err = errors.Join(err, enableErr)
	}()
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err = tx.Exec(schemaV36); err != nil {
		return err
	}
	var invalid int
	if err = tx.QueryRow("SELECT count(*) FROM pragma_foreign_key_check").Scan(&invalid); err != nil {
		return err
	}
	if invalid != 0 {
		return fmt.Errorf("SCHEMA_MISMATCH: 迁移36发现 %d 条无效外键", invalid)
	}
	if _, err = tx.Exec("INSERT INTO schema_migrations VALUES(36,?,?,?)", hashToken(schemaV36), Version, Now()); err != nil {
		return err
	}
	return tx.Commit()
}

// Rebuild the binding table without changing any deployment ID or rewriting
// the JSON, historical jobs, QA associations, plans or release pointers.
