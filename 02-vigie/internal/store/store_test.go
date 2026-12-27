package store

import (
	"context"
	"errors"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

var t0 = time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)

func open(t *testing.T) *Store {
	t.Helper()
	s, err := Open(filepath.Join(t.TempDir(), "base de test #1.db"), true)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	return s
}

func must[T any](t *testing.T) func(T, error) T {
	return func(v T, err error) T {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}

func create(t *testing.T, s *Store, threshold int) Monitor {
	t.Helper()
	return must[Monitor](t)(s.CreateMonitor(t.Context(), Settings{Name: "Site", URL: "https://site.test", IntervalS: 60, TimeoutMS: 1000, FailureThreshold: threshold}, t0))
}

func result(minute int, ok bool) Result {
	r := Result{At: t0.Add(time.Duration(minute) * time.Minute), OK: ok, Status: 200, Latency: 100 * time.Millisecond}
	if !ok {
		r.Status, r.Error = 500, "Code HTTP 500"
	}
	return r
}

func TestNext(t *testing.T) {
	for _, c := range []struct {
		name            string
		state           State
		failures, limit int
		ok              bool
		want            State
		wantFailures    int
	}{
		{"premier succès", Pending, 0, 2, true, Up, 0},
		{"échec isolé sans effet", Up, 0, 2, false, Up, 1},
		{"seuil atteint", Up, 1, 2, false, Down, 2},
		{"seuil de un", Pending, 0, 1, false, Down, 1},
		{"un succès remet le compteur à zéro", Up, 1, 2, true, Up, 0},
		{"rétablissement immédiat", Down, 9, 3, true, Up, 0},
		{"panne prolongée", Down, 3, 3, false, Down, 4},
	} {
		t.Run(c.name, func(t *testing.T) {
			state, failures := Next(c.state, c.failures, c.limit, c.ok)
			if state != c.want || failures != c.wantFailures {
				t.Errorf("obtenu %s/%d, attendu %s/%d", state, failures, c.want, c.wantFailures)
			}
		})
	}
}

func TestIncidentLifecycle(t *testing.T) {
	s, ctx := open(t), t.Context()
	m := create(t, s, 2)
	for i, ok := range []bool{true, false, true, false, false, false, true} {
		if !must[bool](t)(s.Record(ctx, m, result(i, ok))) {
			t.Fatalf("mesure %d ignorée", i)
		}
	}
	incidents := must[[]Incident](t)(s.Incidents(ctx, m.ID, 10))
	if len(incidents) != 1 {
		t.Fatalf("un seul incident attendu : %+v", incidents)
	}
	if i := incidents[0]; i.StartedAt != result(4, false).At.UnixMilli() || i.ResolvedAt == nil || *i.ResolvedAt != result(6, true).At.UnixMilli() {
		t.Errorf("bornes de l'incident inattendues : %+v", i)
	}
	messages := must[[]Message](t)(s.DueMessages(ctx, t0.Add(time.Hour), 10))
	if len(messages) != 2 || !strings.Contains(messages[0].Payload, "incident.opened") || !strings.Contains(messages[1].Payload, "incident.resolved") {
		t.Fatalf("notifications inattendues : %+v", messages)
	}
	if !strings.Contains(messages[1].Payload, `"startedAt":"2026-01-01T12:04:00Z","resolvedAt":"2026-01-01T12:06:00Z"`) {
		t.Errorf("dates absentes de %s", messages[1].Payload)
	}
}

func TestRecordIgnoresOutdatedChecks(t *testing.T) {
	s, ctx := open(t), t.Context()
	m := create(t, s, 1)
	must[Monitor](t)(s.UpdateMonitor(ctx, m.ID, m.Settings, t0))
	if must[bool](t)(s.Record(ctx, m, result(0, false))) {
		t.Error("une vérification antérieure à la modification a été prise en compte")
	}
	if err := s.DeleteMonitor(ctx, m.ID); err != nil {
		t.Fatal(err)
	}
	if must[bool](t)(s.Record(ctx, m, result(0, false))) {
		t.Error("mesure acceptée pour une sonde supprimée")
	}
	if err := s.DeleteMonitor(ctx, m.ID); !errors.Is(err, ErrNotFound) {
		t.Errorf("ErrNotFound attendu, obtenu %v", err)
	}
}

func TestClaimReservesOnce(t *testing.T) {
	s, ctx := open(t), t.Context()
	a := create(t, s, 1)
	paused := a.Settings
	paused.Paused = true
	must[Monitor](t)(s.CreateMonitor(ctx, paused, t0))
	if got := must[[]Monitor](t)(s.Claim(ctx, t0, 10)); len(got) != 1 || got[0].ID != a.ID {
		t.Fatalf("seule la sonde active était attendue : %+v", got)
	}
	if got := must[[]Monitor](t)(s.Claim(ctx, t0.Add(59*time.Second), 10)); len(got) != 0 {
		t.Error("réservée avant la fin de l'intervalle")
	}
	if err := s.CheckNow(ctx, a.ID, t0.Add(5*time.Second)); err != nil {
		t.Fatal(err)
	}
	if got := must[[]Monitor](t)(s.Claim(ctx, t0.Add(5*time.Second), 10)); len(got) != 1 {
		t.Error("la vérification immédiate n'a pas été prise en compte")
	}
}

func TestStatsAndPurge(t *testing.T) {
	s, ctx := open(t), t.Context()
	m := create(t, s, 5)
	if sum := must[Summary](t)(s.Summarize(ctx, m.ID, t0, 40)); sum.Uptime != nil || len(sum.Recent) != 0 {
		t.Errorf("aucune mesure : %+v", sum)
	}
	for i, ok := range []bool{true, true, false, true} {
		must[bool](t)(s.Record(ctx, m, result(i, ok)))
	}
	sum := must[Summary](t)(s.Summarize(ctx, m.ID, t0, 3))
	if *sum.Uptime != 0.75 || len(sum.Recent) != 3 || sum.Recent[0].At >= sum.Recent[2].At {
		t.Errorf("résumé inattendu : %v %+v", *sum.Uptime, sum.Recent)
	}
	b := must[[]Bucket](t)(s.History(ctx, m.ID, t0, t0.Add(time.Hour), 2*time.Minute))
	if len(b) != 2 || b[1].At != t0.Add(2*time.Minute).UnixMilli() || b[1].Total != 2 || b[1].Failed != 1 || *b[1].AvgMS != 100 {
		t.Errorf("tranches inattendues : %+v", b)
	}
	if err := s.Purge(ctx, t0.Add(2*time.Minute), t0); err != nil {
		t.Fatal(err)
	}
	if sum := must[Summary](t)(s.Summarize(ctx, m.ID, t0, 40)); len(sum.Recent) != 2 {
		t.Errorf("2 mesures attendues après purge, %d trouvées", len(sum.Recent))
	}
}

func TestDataSurvivesRestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "v.db")
	s := must[*Store](t)(Open(path, false))
	create(t, s, 1)
	s.Close()
	s = must[*Store](t)(Open(path, false))
	defer s.Close()
	if got := must[[]Monitor](t)(s.Monitors(context.Background())); len(got) != 1 {
		t.Errorf("sonde perdue au redémarrage : %+v", got)
	}
}
