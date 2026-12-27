package store

import (
	"context"
	"database/sql"
	"time"
)

// Summary accompagne une sonde dans la liste. Uptime est nul s'il n'y a aucune mesure.
type Summary struct {
	Uptime *float64 `json:"uptime"`
	Recent []Check  `json:"recent"`
}

func scanCheck(r *sql.Rows) (c Check, err error) {
	return c, r.Scan(&c.At, &c.OK, &c.LatencyMS)
}

// Summarize renvoie la disponibilité depuis since et les dernières mesures, de la plus ancienne à la plus récente.
func (s *Store) Summarize(ctx context.Context, id int64, since time.Time, recent int) (Summary, error) {
	var out Summary
	err := s.db.QueryRowContext(ctx, "SELECT avg(ok) FROM checks WHERE monitor_id = ? AND at >= ?", id, since.UnixMilli()).Scan(&out.Uptime)
	if err != nil {
		return out, err
	}
	out.Recent, err = query(ctx, s, scanCheck, `
		SELECT at, ok, latency_ms FROM (SELECT * FROM checks WHERE monitor_id = ? ORDER BY at DESC LIMIT ?) ORDER BY at`, id, recent)
	return out, err
}

// Bucket agrège les mesures d'une tranche de temps. AvgMS ne porte que sur les succès.
type Bucket struct {
	At     int64    `json:"at"`
	AvgMS  *float64 `json:"avgMs"`
	MaxMS  *int64   `json:"maxMs"`
	Total  int      `json:"total"`
	Failed int      `json:"failed"`
}

// History agrège les mesures de [from, to[ par tranches ; les tranches vides sont omises.
func (s *Store) History(ctx context.Context, id int64, from, to time.Time, step time.Duration) ([]Bucket, error) {
	return query(ctx, s, func(r *sql.Rows) (b Bucket, err error) {
		return b, r.Scan(&b.At, &b.AvgMS, &b.MaxMS, &b.Total, &b.Failed)
	}, `SELECT ?2 + (at - ?2) / ?4 * ?4 AS bucket, avg(CASE WHEN ok THEN latency_ms END), max(CASE WHEN ok THEN latency_ms END),
			count(*), sum(1 - ok)
		FROM checks WHERE monitor_id = ?1 AND at >= ?2 AND at < ?3 GROUP BY bucket ORDER BY bucket`,
		id, from.UnixMilli(), to.UnixMilli(), step.Milliseconds())
}

func (s *Store) Incidents(ctx context.Context, monitorID int64, limit int) ([]Incident, error) {
	return query(ctx, s, func(r *sql.Rows) (i Incident, err error) {
		return i, r.Scan(&i.ID, &i.MonitorID, &i.StartedAt, &i.ResolvedAt, &i.Cause)
	}, "SELECT id, monitor_id, started_at, resolved_at, cause FROM incidents WHERE monitor_id = ? ORDER BY started_at DESC, id DESC LIMIT ?", monitorID, limit)
}
