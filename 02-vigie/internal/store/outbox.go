package store

import (
	"context"
	"database/sql"
	"time"
)

type Message struct {
	ID       int64
	Payload  string
	Attempts int
}

func (s *Store) DueMessages(ctx context.Context, now time.Time, limit int) ([]Message, error) {
	return query(ctx, s, func(r *sql.Rows) (m Message, err error) {
		return m, r.Scan(&m.ID, &m.Payload, &m.Attempts)
	}, `SELECT id, payload, attempts FROM outbox
		WHERE delivered_at IS NULL AND failed_at IS NULL AND next_at <= ? ORDER BY id LIMIT ?`, now.UnixMilli(), limit)
}

func (s *Store) MarkDelivered(ctx context.Context, id int64, now time.Time) error {
	_, err := s.db.ExecContext(ctx, "UPDATE outbox SET delivered_at = ?, attempts = attempts + 1, last_error = '' WHERE id = ?", now.UnixMilli(), id)
	return err
}

// MarkFailed programme une nouvelle tentative à retryAt, ou abandonne si retryAt est nul.
func (s *Store) MarkFailed(ctx context.Context, id int64, cause string, now time.Time, retryAt *time.Time) error {
	var err error
	if retryAt == nil {
		_, err = s.db.ExecContext(ctx, "UPDATE outbox SET attempts = attempts + 1, last_error = ?, failed_at = ? WHERE id = ?", cause, now.UnixMilli(), id)
	} else {
		_, err = s.db.ExecContext(ctx, "UPDATE outbox SET attempts = attempts + 1, last_error = ?, next_at = ? WHERE id = ?", cause, retryAt.UnixMilli(), id)
	}
	return err
}
