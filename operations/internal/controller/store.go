package controller

import (
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/google/uuid"
	"golang.org/x/crypto/bcrypt"
	_ "modernc.org/sqlite"
)

const Version = "0.2.0"
const SchemaVersion = 36

type Store struct {
	DB   *sql.DB
	Dir  string
	Key  []byte
	lock *os.File
	mu   sync.Mutex // Serialize writes spanning SQLite and protected files.
}

func Now() string { return time.Now().UTC().Format("2006-01-02T15:04:05.000000000Z") }
func randomToken() string {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}
func hashToken(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) }

func privatePath(path string, directory bool) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if info.Mode()&os.ModeSymlink != 0 || info.IsDir() != directory {
		return fmt.Errorf("UNSAFE_PATH: %s", path)
	}
	if directory {
		return os.Chmod(path, 0700)
	}
	return os.Chmod(path, 0600)
}

func Open(dir string) (*Store, error) {
	return openStateDirectory(dir, prepareCurrentSchema, func(s *Store, _ int) error {
		return s.verifyCurrentCredentials()
	})
}

func openStateDirectory(dir string, prepareSchema func(*sql.DB, int) error, validateStore func(*Store, int) error) (*Store, error) {
	abs, err := filepath.Abs(dir)
	if err != nil {
		return nil, err
	}
	if err = os.MkdirAll(abs, 0700); err != nil {
		return nil, fmt.Errorf("STATE_DIRECTORY: %w", err)
	}
	if err = privatePath(abs, true); err != nil {
		return nil, err
	}
	lockPath := filepath.Join(abs, "controller.lock")
	if _, err = os.Lstat(lockPath); err == nil {
		if err = privatePath(lockPath, false); err != nil {
			return nil, err
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	f, err := os.OpenFile(lockPath, os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	if err = lockFile(f); err != nil {
		f.Close()
		return nil, err
	}
	s := &Store{Dir: abs, lock: f}
	ok := false
	defer func() {
		if !ok {
			s.Close()
		}
	}()
	dbPath := filepath.Join(abs, "controller.sqlite")
	if _, err = os.Lstat(dbPath); err == nil {
		if err = privatePath(dbPath, false); err != nil {
			return nil, err
		}
	} else if !os.IsNotExist(err) {
		return nil, err
	}
	s.DB, err = sql.Open("sqlite", dbPath)
	if err != nil {
		return nil, err
	}
	s.DB.SetMaxOpenConns(1)
	if _, err = s.DB.Exec("PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;"); err != nil {
		return nil, err
	}
	var version int
	if err = s.DB.QueryRow("PRAGMA user_version").Scan(&version); err != nil {
		return nil, err
	}
	if version > SchemaVersion {
		return nil, fmt.Errorf("SCHEMA_TOO_NEW: 数据库 %d，程序支持 %d", version, SchemaVersion)
	}
	if err = prepareSchema(s.DB, version); err != nil {
		return nil, err
	}
	if _, err = s.DB.Exec("PRAGMA journal_mode=WAL;"); err != nil {
		return nil, err
	}
	if err = privatePath(dbPath, false); err != nil {
		return nil, err
	}
	secretDir := filepath.Join(abs, "secrets")
	if err = os.MkdirAll(secretDir, 0700); err != nil {
		return nil, err
	}
	if err = privatePath(secretDir, true); err != nil {
		return nil, err
	}
	keyPath := filepath.Join(abs, "master.key")
	if _, err = os.Lstat(keyPath); err == nil {
		if err = privatePath(keyPath, false); err != nil {
			return nil, err
		}
		s.Key, err = os.ReadFile(keyPath)
	} else if os.IsNotExist(err) {
		var count int
		if err = s.DB.QueryRow("SELECT count(*) FROM credential_refs").Scan(&count); err != nil {
			return nil, err
		}
		if count > 0 {
			return nil, errors.New("KEY_MISSING: 存在凭据，拒绝生成替代密钥")
		}
		if version >= 29 {
			if err = s.DB.QueryRow("SELECT count(*) FROM software_login_accounts").Scan(&count); err != nil {
				return nil, err
			}
			if count > 0 {
				return nil, errors.New("KEY_MISSING: 存在软件登录账号，拒绝生成替代密钥")
			}
		}
		if version >= 30 {
			if err = s.DB.QueryRow("SELECT count(*) FROM application_jenkins_monitors").Scan(&count); err != nil {
				return nil, err
			}
			if count > 0 {
				return nil, errors.New("KEY_MISSING: 存在 Jenkins 查询凭据，拒绝生成替代密钥")
			}
		}
		if version >= 32 {
			if err = s.DB.QueryRow("SELECT count(*) FROM application_qa_monitors").Scan(&count); err != nil {
				return nil, err
			}
			if count > 0 {
				return nil, errors.New("KEY_MISSING: 存在模块 QA 凭据，拒绝生成替代密钥")
			}
		}
		if version >= 33 {
			if err = s.DB.QueryRow("SELECT count(*) FROM application_jenkins_connections").Scan(&count); err != nil {
				return nil, err
			}
			if count > 0 {
				return nil, errors.New("KEY_MISSING: 存在项目 Jenkins 凭据，拒绝生成替代密钥")
			}
		}
		s.Key = make([]byte, 32)
		if _, err = rand.Read(s.Key); err == nil {
			err = writeExclusive(keyPath, s.Key)
		}
	}
	if err != nil {
		return nil, err
	}
	if len(s.Key) != 32 {
		return nil, errors.New("KEY_INVALID: 密钥必须为32字节")
	}
	if err = s.verifySecrets(); err != nil {
		return nil, err
	}
	if err = validateStore(s, version); err != nil {
		return nil, err
	}
	if err = s.seedBuiltinCommandTemplates(); err != nil {
		return nil, err
	}
	if err = s.seedSoftwareManagementPresets(); err != nil {
		return nil, err
	}
	if _, err = s.DB.Exec("DELETE FROM sessions WHERE expires_at<=? OR last_seen<?", time.Now().Unix(), time.Now().Add(-30*time.Minute).Unix()); err != nil {
		return nil, err
	}
	ok = true
	return s, nil
}

func (s *Store) Close() error {
	if s.DB != nil {
		s.DB.Close()
	}
	if s.lock != nil {
		return s.lock.Close()
	}
	return nil
}
func writeExclusive(path string, data []byte) error {
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	if _, err = f.Write(data); err == nil {
		err = f.Sync()
	}
	closeErr := f.Close()
	if err != nil {
		os.Remove(path)
		return err
	}
	return closeErr
}

var usernamePattern = regexp.MustCompile(`^[a-z][a-z0-9_.-]{2,31}$`)

func ValidatePassword(password string) error {
	if len(password) < 6 || len(password) > 64 {
		return errors.New("密码长度须为6–64字节")
	}
	var letter, digit bool
	for _, r := range password {
		if r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' {
			letter = true
		}
		if r >= '0' && r <= '9' {
			digit = true
		}
	}
	if !letter || !digit {
		return errors.New("密码须包含英文字母和数字")
	}
	return nil
}

func (s *Store) InitAdmin(username, password string) error {
	username = strings.ToLower(strings.TrimSpace(username))
	if !usernamePattern.MatchString(username) {
		return errors.New("账号须为3–32位小写字母、数字、点、横线或下划线，并以字母开头")
	}
	if err := ValidatePassword(password); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var count int
	if err := s.DB.QueryRow("SELECT count(*) FROM admins").Scan(&count); err != nil {
		return err
	}
	if count != 0 {
		return errors.New("ALREADY_INITIALIZED: 管理员已存在")
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), 12)
	if err != nil {
		return err
	}
	tx, err := s.DB.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	id := uuid.NewString()
	if _, err = tx.Exec("INSERT INTO admins(id,username,password_hash,created_at) VALUES(?,?,?,?)", id, username, hash, Now()); err != nil {
		return err
	}
	if err = auditTx(tx, username, "ADMIN_INITIALIZED", id, "SUCCESS", ""); err != nil {
		return err
	}
	return tx.Commit()
}

func auditTx(tx *sql.Tx, actor, action, object, result, trace string) error {
	_, err := tx.Exec("INSERT INTO audit VALUES(?,?,?,?,?,?,?)", uuid.NewString(), actor, action, object, result, trace, Now())
	return err
}
