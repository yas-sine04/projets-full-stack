package engine

import (
	"context"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"vigie/internal/store"
)

type fakeProber struct {
	running, peak, calls atomic.Int32
	block                chan struct{}
}

func (f *fakeProber) Check(ctx context.Context, _ store.Monitor) store.Result {
	f.calls.Add(1)
	n := f.running.Add(1)
	defer f.running.Add(-1)
	for p := f.peak.Load(); n > p && !f.peak.CompareAndSwap(p, n); p = f.peak.Load() {
	}
	select {
	case <-f.block:
	case <-ctx.Done():
	}
	return store.Result{At: time.Now(), OK: ctx.Err() == nil}
}

func setup(t *testing.T, monitors int) (*Engine, *fakeProber) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"), false)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	for range monitors {
		if _, err := st.CreateMonitor(t.Context(), store.Settings{Name: "s", URL: "http://x", IntervalS: 60, TimeoutMS: 1000, FailureThreshold: 1}, time.Now()); err != nil {
			t.Fatal(err)
		}
	}
	p := &fakeProber{block: make(chan struct{})}
	return &Engine{Store: st, Prober: p, Hub: NewHub(), Workers: 3, Retention: time.Hour, Tick: 5 * time.Millisecond}, p
}

func eventually(t *testing.T, what string, cond func() bool) {
	t.Helper()
	for deadline := time.Now().Add(5 * time.Second); time.Now().Before(deadline); time.Sleep(5 * time.Millisecond) {
		if cond() {
			return
		}
	}
	t.Fatalf("délai dépassé : %s", what)
}

func TestRunChecksEveryMonitorOnceWithinConcurrencyLimit(t *testing.T) {
	e, p := setup(t, 10)
	events, unsubscribe := e.Hub.Subscribe()
	defer unsubscribe()
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan struct{})
	go func() { e.Run(ctx); close(done) }()

	eventually(t, "3 vérifications simultanées", func() bool { return p.running.Load() == 3 })
	close(p.block)
	seen := map[int64]bool{}
	for len(seen) < 10 {
		select {
		case id := <-events:
			seen[id] = true
		case <-time.After(5 * time.Second):
			t.Fatalf("%d sondes vérifiées sur 10", len(seen))
		}
	}
	cancel()
	<-done
	if p.peak.Load() != 3 || p.calls.Load() != 10 {
		t.Errorf("simultanéité %d (attendu 3), appels %d (attendu 10)", p.peak.Load(), p.calls.Load())
	}
}

func TestShutdownDoesNotRecordFalseFailures(t *testing.T) {
	e, p := setup(t, 1)
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan struct{})
	go func() { e.Run(ctx); close(done) }()
	eventually(t, "vérification en cours", func() bool { return p.running.Load() == 1 })
	cancel()
	<-done
	monitors, err := e.Store.Monitors(context.Background())
	if err != nil || monitors[0].State != store.Pending || monitors[0].LastCheckedAt != nil {
		t.Errorf("l'arrêt a été enregistré comme une panne : %+v %v", monitors, err)
	}
}

func TestSlowSubscriberNeverBlocks(t *testing.T) {
	h := NewHub()
	_, unsubscribe := h.Subscribe()
	defer unsubscribe()
	for i := range int64(1000) {
		h.Publish(i)
	}
}
