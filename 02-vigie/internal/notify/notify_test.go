package notify

import (
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"
	"time"

	"vigie/internal/store"
)

const secret = "un-secret-de-webhook"

func setup(t *testing.T, h http.HandlerFunc) (*Notifier, time.Time) {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"), true)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(h)
	t.Cleanup(func() { srv.Close(); st.Close() })
	now := time.Now().Truncate(time.Second)
	m, err := st.CreateMonitor(t.Context(), store.Settings{Name: "Site", URL: "http://x", IntervalS: 60, TimeoutMS: 1000, FailureThreshold: 1}, now)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.Record(t.Context(), m, store.Result{At: now, Error: "Délai dépassé"}); err != nil {
		t.Fatal(err)
	}
	return &Notifier{Store: st, URL: srv.URL, Secret: secret, Client: srv.Client()}, now
}

func TestDeliversSignedMessageOnce(t *testing.T) {
	calls := 0
	n, now := setup(t, func(_ http.ResponseWriter, r *http.Request) {
		calls++
		body, _ := io.ReadAll(r.Body)
		if want := Sign(secret, r.Header.Get("X-Vigie-Timestamp"), string(body)); r.Header.Get("X-Vigie-Signature") != want {
			t.Errorf("signature %q, attendu %q", r.Header.Get("X-Vigie-Signature"), want)
		}
	})
	for range 2 {
		if err := n.Flush(t.Context(), now); err != nil {
			t.Fatal(err)
		}
	}
	if calls != 1 {
		t.Errorf("%d livraisons au lieu d'une", calls)
	}
}

func TestRetriesWithBackoffThenGivesUp(t *testing.T) {
	var deliveries []string
	n, now := setup(t, func(w http.ResponseWriter, r *http.Request) {
		deliveries = append(deliveries, r.Header.Get("X-Vigie-Delivery"))
		w.WriteHeader(http.StatusBadGateway)
	})
	flush := func(at time.Time) {
		if err := n.Flush(t.Context(), at); err != nil {
			t.Fatal(err)
		}
	}
	flush(now)
	flush(now.Add(9 * time.Second))
	if len(deliveries) != 1 {
		t.Fatalf("nouvelle tentative trop tôt (%d appels)", len(deliveries))
	}
	for i := range 20 {
		flush(now.Add(time.Duration(i+1) * 2 * time.Hour))
	}
	if len(deliveries) != MaxAttempts {
		t.Errorf("%d tentatives, attendu %d", len(deliveries), MaxAttempts)
	}
	for _, d := range deliveries {
		if d != deliveries[0] {
			t.Error("l'identifiant de livraison doit rester stable")
		}
	}
}

func TestSignatureIsStable(t *testing.T) {
	// Valeur obtenue avec : printf '1700000000.{}' | openssl dgst -sha256 -hmac secret
	const want = "sha256=b8569b78799ff9e3cbff0fc2d63a33a2b57f3282abd07c37ae5e8e7d79a5f163"
	if got := Sign("secret", "1700000000", "{}"); got != want {
		t.Errorf("obtenu %s", got)
	}
}

func TestBackoff(t *testing.T) {
	for attempts, want := range map[int]time.Duration{1: 10 * time.Second, 2: 20 * time.Second, 4: 80 * time.Second, 10: time.Hour, 500: time.Hour} {
		if got := Backoff(attempts); got != want {
			t.Errorf("Backoff(%d) = %v, attendu %v", attempts, got, want)
		}
	}
}
