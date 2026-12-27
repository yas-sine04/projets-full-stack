// Package store conserve sondes, mesures, incidents et notifications dans SQLite.
package store

import (
	"context"
	"database/sql"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"time"

	_ "modernc.org/sqlite"
)

//go:embed schema.sql
var schema string

var ErrNotFound = errors.New("introuvable")

type State string

const (
	Pending State = "pending"
	Up      State = "up"
	Down    State = "down"
)

// Settings regroupe ce que l'utilisateur configure sur une sonde.
type Settings struct {
	Name             string `json:"name"`
	URL              string `json:"url"`
	IntervalS        int    `json:"intervalS"`
	TimeoutMS        int    `json:"timeoutMs"`
	ExpectedStatus   int    `json:"expectedStatus"`
	Keyword          string `json:"keyword"`
	FailureThreshold int    `json:"failureThreshold"`
	Paused           bool   `json:"paused"`
	Public           bool   `json:"public"`
}

type Monitor struct {
	ID int64 `json:"id"`
	Settings
	State         State  `json:"state"`
	Failures      int    `json:"failures"`
	LastCheckedAt *int64 `json:"lastCheckedAt"`
	LastError     string `json:"lastError"`
	CertExpiresAt *int64 `json:"certExpiresAt"`
	Revision      int64  `json:"-"`
}

// Result est l'issue d'une vérification.
type Result struct {
	At            time.Time
	OK            bool
	Status        int
	Latency       time.Duration
	Error         string
	CertExpiresAt *time.Time
}

type Check struct {
	At        int64 `json:"at"`
	OK        bool  `json:"ok"`
	LatencyMS int64 `json:"latencyMs"`
}

type Incident struct {
	ID         int64  `json:"id"`
	MonitorID  int64  `json:"monitorId"`
	StartedAt  int64  `json:"startedAt"`
	ResolvedAt *int64 `json:"resolvedAt"`
	Cause      string `json:"cause"`
}

// Event est le corps envoyé au webhook.
type Event struct {
	Type       string `json:"type"` // "incident.opened" ou "incident.resolved"
	IncidentID int64  `json:"incidentId"`
	Monitor    string `json:"monitor"`
	URL        string `json:"url"`
	Cause      string `json:"cause"`
	StartedAt  string `json:"startedAt"`
	ResolvedAt string `json:"resolvedAt,omitempty"`
}

type Store struct {
	db *sql.DB
	// notify indique si les changements d'état doivent produire une notification.
	notify bool
}

func Open(path string, notify bool) (*Store, error) {
	pragmas := url.Values{"_pragma": {"busy_timeout(5000)", "journal_mode(WAL)", "synchronous(NORMAL)", "foreign_keys(1)"}}
	db, err := sql.Open("sqlite", "file:"+(&url.URL{Path: path}).EscapedPath()+"?"+pragmas.Encode())
	if err != nil {
		return nil, err
	}
	// SQLite n'accepte qu'un écrivain : une connexion unique évite toute erreur de verrou.
	// Conséquence à respecter ici : fermer un curseur avant de lancer la requête suivante.
	db.SetMaxOpenConns(1)
	if _, err := db.Exec(schema); err != nil {
		db.Close()
		return nil, fmt.Errorf("initialisation de %s : %w", path, err)
	}
	return &Store{db: db, notify: notify}, nil
}

func (s *Store) Close() error { return s.db.Close() }

func (s *Store) Ping(ctx context.Context) error {
	_, err := s.db.ExecContext(ctx, "SELECT 1")
	return err
}

func (s *Store) tx(ctx context.Context, run func(*sql.Tx) error) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if err := run(tx); err != nil {
		return err
	}
	return tx.Commit()
}

const monitorColumns = `id, name, url, interval_s, timeout_ms, expected_status, keyword, failure_threshold,
	paused, public, state, failures, last_checked_at, last_error, cert_expires_at, revision`

func scanMonitor(row interface{ Scan(...any) error }) (Monitor, error) {
	var m Monitor
	err := row.Scan(&m.ID, &m.Name, &m.URL, &m.IntervalS, &m.TimeoutMS, &m.ExpectedStatus, &m.Keyword, &m.FailureThreshold,
		&m.Paused, &m.Public, &m.State, &m.Failures, &m.LastCheckedAt, &m.LastError, &m.CertExpiresAt, &m.Revision)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNotFound
	}
	return m, err
}

func query[T any](ctx context.Context, s *Store, scan func(*sql.Rows) (T, error), q string, args ...any) ([]T, error) {
	rows, err := s.db.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []T{}
	for rows.Next() {
		v, err := scan(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, v)
	}
	return out, rows.Err()
}

func rowMonitor(r *sql.Rows) (Monitor, error) { return scanMonitor(r) }

func (s *Store) Monitors(ctx context.Context) ([]Monitor, error) {
	return query(ctx, s, rowMonitor, "SELECT "+monitorColumns+" FROM monitors ORDER BY name COLLATE NOCASE, id")
}

func (s *Store) Monitor(ctx context.Context, id int64) (Monitor, error) {
	return scanMonitor(s.db.QueryRowContext(ctx, "SELECT "+monitorColumns+" FROM monitors WHERE id = ?", id))
}

func (s *Store) CreateMonitor(ctx context.Context, c Settings, now time.Time) (Monitor, error) {
	return scanMonitor(s.db.QueryRowContext(ctx, `
		INSERT INTO monitors (name, url, interval_s, timeout_ms, expected_status, keyword, failure_threshold, paused, public, next_check_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING `+monitorColumns,
		c.Name, c.URL, c.IntervalS, c.TimeoutMS, c.ExpectedStatus, c.Keyword, c.FailureThreshold, c.Paused, c.Public, now.UnixMilli()))
}

// UpdateMonitor applique les réglages et planifie une vérification immédiate.
// L'état et l'incident éventuel sont conservés : c'est la prochaine mesure qui les fera évoluer.
func (s *Store) UpdateMonitor(ctx context.Context, id int64, c Settings, now time.Time) (Monitor, error) {
	return scanMonitor(s.db.QueryRowContext(ctx, `
		UPDATE monitors SET name = ?, url = ?, interval_s = ?, timeout_ms = ?, expected_status = ?, keyword = ?,
			failure_threshold = ?, paused = ?, public = ?, next_check_at = ?, revision = revision + 1
		WHERE id = ? RETURNING `+monitorColumns,
		c.Name, c.URL, c.IntervalS, c.TimeoutMS, c.ExpectedStatus, c.Keyword, c.FailureThreshold, c.Paused, c.Public, now.UnixMilli(), id))
}

func (s *Store) DeleteMonitor(ctx context.Context, id int64) error {
	return affected(s.db.ExecContext(ctx, "DELETE FROM monitors WHERE id = ?", id))
}

// CheckNow avance la prochaine vérification d'une sonde active.
func (s *Store) CheckNow(ctx context.Context, id int64, now time.Time) error {
	return affected(s.db.ExecContext(ctx, "UPDATE monitors SET next_check_at = ? WHERE id = ? AND paused = 0", now.UnixMilli(), id))
}

func affected(res sql.Result, err error) error {
	if err != nil {
		return err
	}
	if n, err := res.RowsAffected(); err != nil || n > 0 {
		return err
	}
	return ErrNotFound
}

// Claim réserve jusqu'à limit sondes échues en repoussant leur échéance d'un intervalle.
func (s *Store) Claim(ctx context.Context, now time.Time, limit int) ([]Monitor, error) {
	return query(ctx, s, rowMonitor, `
		UPDATE monitors SET next_check_at = ?1 + interval_s * 1000
		WHERE id IN (SELECT id FROM monitors WHERE paused = 0 AND next_check_at <= ?1 ORDER BY next_check_at LIMIT ?2)
		RETURNING `+monitorColumns, now.UnixMilli(), limit)
}

// Next calcule l'état suivant d'une sonde. Elle n'est déclarée en panne qu'après
// threshold échecs consécutifs, et rétablie dès le premier succès.
func Next(state State, failures, threshold int, ok bool) (State, int) {
	if ok {
		return Up, 0
	}
	failures++
	if failures >= threshold {
		return Down, failures
	}
	return state, failures
}

// Record enregistre une mesure et ouvre ou clôt l'incident correspondant.
// Elle est ignorée (false) si la sonde a été modifiée ou supprimée entre-temps.
func (s *Store) Record(ctx context.Context, m Monitor, r Result) (recorded bool, err error) {
	err = s.tx(ctx, func(tx *sql.Tx) error {
		cur, err := scanMonitor(tx.QueryRowContext(ctx, "SELECT "+monitorColumns+" FROM monitors WHERE id = ?", m.ID))
		if errors.Is(err, ErrNotFound) || (err == nil && cur.Revision != m.Revision) {
			return nil
		}
		if err != nil {
			return err
		}
		at := r.At.UnixMilli()
		if _, err := tx.ExecContext(ctx, "INSERT INTO checks (monitor_id, at, ok, status, latency_ms, error) VALUES (?, ?, ?, ?, ?, ?)",
			m.ID, at, r.OK, r.Status, r.Latency.Milliseconds(), r.Error); err != nil {
			return err
		}
		state, failures := Next(cur.State, cur.Failures, cur.FailureThreshold, r.OK)
		var cert *int64
		if r.CertExpiresAt != nil {
			v := r.CertExpiresAt.UnixMilli()
			cert = &v
		}
		if _, err := tx.ExecContext(ctx, `UPDATE monitors SET state = ?, failures = ?, last_checked_at = ?, last_error = ?,
			cert_expires_at = CASE WHEN ? THEN ? ELSE cert_expires_at END WHERE id = ?`,
			state, failures, at, r.Error, r.OK || cert != nil, cert, m.ID); err != nil {
			return err
		}
		recorded = true
		if state == cur.State {
			return nil
		}

		event := Event{Monitor: cur.Name, URL: cur.URL}
		switch {
		case state == Down:
			event.Type, event.Cause, event.StartedAt = "incident.opened", r.Error, stamp(at)
			err = tx.QueryRowContext(ctx, "INSERT INTO incidents (monitor_id, started_at, cause) VALUES (?, ?, ?) RETURNING id",
				m.ID, at, r.Error).Scan(&event.IncidentID)
		case cur.State == Down:
			var started int64
			event.Type, event.ResolvedAt = "incident.resolved", stamp(at)
			err = tx.QueryRowContext(ctx, "UPDATE incidents SET resolved_at = ? WHERE monitor_id = ? AND resolved_at IS NULL RETURNING id, cause, started_at",
				at, m.ID).Scan(&event.IncidentID, &event.Cause, &started)
			event.StartedAt = stamp(started)
		default: // première mesure réussie
			return nil
		}
		if err != nil || !s.notify {
			return err
		}
		payload, err := json.Marshal(event)
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, "INSERT INTO outbox (payload, next_at) VALUES (?, ?)", string(payload), at)
		return err
	})
	return recorded && err == nil, err
}

func stamp(ms int64) string { return time.UnixMilli(ms).UTC().Format(time.RFC3339) }

// Purge supprime les mesures antérieures à before et les données devenues inutiles.
func (s *Store) Purge(ctx context.Context, before, now time.Time) error {
	return s.tx(ctx, func(tx *sql.Tx) error {
		for _, q := range []struct {
			sql string
			arg int64
		}{
			{"DELETE FROM checks WHERE at < ?", before.UnixMilli()},
			{"DELETE FROM outbox WHERE coalesce(delivered_at, failed_at) < ?", before.UnixMilli()},
			{"DELETE FROM sessions WHERE expires_at < ?", now.UnixMilli()},
		} {
			if _, err := tx.ExecContext(ctx, q.sql, q.arg); err != nil {
				return err
			}
		}
		return nil
	})
}

func (s *Store) AddSession(ctx context.Context, hash []byte, expires time.Time) error {
	_, err := s.db.ExecContext(ctx, "INSERT INTO sessions (token_hash, expires_at) VALUES (?, ?)", hash, expires.UnixMilli())
	return err
}

func (s *Store) HasSession(ctx context.Context, hash []byte, now time.Time) (ok bool, err error) {
	err = s.db.QueryRowContext(ctx, "SELECT EXISTS (SELECT 1 FROM sessions WHERE token_hash = ? AND expires_at > ?)", hash, now.UnixMilli()).Scan(&ok)
	return ok, err
}

func (s *Store) DeleteSession(ctx context.Context, hash []byte) error {
	_, err := s.db.ExecContext(ctx, "DELETE FROM sessions WHERE token_hash = ?", hash)
	return err
}
