package httpapi

import (
	"bufio"
	"encoding/json"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"testing/fstest"
	"time"

	"vigie/internal/engine"
	"vigie/internal/store"
)

const password = "mot-de-passe-test"

type client struct {
	t    *testing.T
	http *http.Client
	base string
	st   *store.Store
	hub  *engine.Hub
}

func start(t *testing.T) *client {
	st, err := store.Open(filepath.Join(t.TempDir(), "t.db"), false)
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	hub := engine.NewHub()
	s := &Server{Store: st, Hub: hub, Password: password, Done: done, Web: fstest.MapFS{
		"index.html": {Data: []byte("<title>Vigie</title>")}, "assets/app.js": {Data: []byte("1")},
	}}
	srv := httptest.NewServer(s.Handler())
	t.Cleanup(func() { close(done); srv.Close(); st.Close() })
	jar, _ := cookiejar.New(nil)
	return &client{t, &http.Client{Jar: jar}, srv.URL, st, hub}
}

func (c *client) do(method, path, body string, headers ...string) (int, string, http.Header) {
	c.t.Helper()
	req, err := http.NewRequest(method, c.base+path, strings.NewReader(body))
	if err != nil {
		c.t.Fatal(err)
	}
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	res, err := c.http.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(data), res.Header
}

func (c *client) login() *client {
	c.t.Helper()
	if status, body, _ := c.do("POST", "/api/login", `{"password":"`+password+`"}`); status != http.StatusNoContent {
		c.t.Fatalf("connexion : %d %s", status, body)
	}
	return c
}

func settings(change string) string {
	m := map[string]any{"name": "Site", "url": "https://site.test/secret", "intervalS": 60, "timeoutMs": 5000, "expectedStatus": 0, "keyword": "", "failureThreshold": 1, "paused": false, "public": true}
	if change != "" {
		if err := json.Unmarshal([]byte(change), &m); err != nil {
			panic(err)
		}
	}
	out, _ := json.Marshal(m)
	return string(out)
}

func TestPrivateRoutesRequireSession(t *testing.T) {
	c := start(t)
	for _, r := range [][2]string{{"GET", "/api/session"}, {"GET", "/api/monitors"}, {"POST", "/api/monitors"}, {"PUT", "/api/monitors/1"},
		{"DELETE", "/api/monitors/1"}, {"POST", "/api/monitors/1/check"}, {"GET", "/api/monitors/1/history?range=24h"}, {"GET", "/api/events"}} {
		if status, _, _ := c.do(r[0], r[1], ""); status != http.StatusUnauthorized {
			t.Errorf("%s %s : %d", r[0], r[1], status)
		}
	}
}

func TestLoginAndLogout(t *testing.T) {
	c := start(t)
	if status, body, _ := c.do("POST", "/api/login", `{"password":"faux"}`); status != 401 || !strings.Contains(body, "BAD_CREDENTIALS") {
		t.Fatalf("%d %s", status, body)
	}
	_, _, h := c.do("POST", "/api/login", `{"password":"`+password+`"}`)
	cookie := h.Get("Set-Cookie")
	if !strings.Contains(cookie, "HttpOnly") || !strings.Contains(cookie, "SameSite=Lax") {
		t.Errorf("cookie : %s", cookie)
	}
	pair, _, _ := strings.Cut(cookie, ";")
	if status, _, _ := c.do("GET", "/api/session", ""); status != 204 {
		t.Errorf("session refusée : %d", status)
	}
	c.do("POST", "/api/logout", "")
	if status, _, _ := c.do("GET", "/api/session", "", "Cookie", pair); status != 401 {
		t.Errorf("le jeton reste valable après déconnexion : %d", status)
	}
}

func TestLoginIsRateLimited(t *testing.T) {
	c := start(t)
	for range 10 {
		c.do("POST", "/api/login", `{"password":"faux"}`)
	}
	if status, _, _ := c.do("POST", "/api/login", `{"password":"`+password+`"}`); status != http.StatusTooManyRequests {
		t.Errorf("11e tentative : %d", status)
	}
}

func TestCrossSiteWritesAreRefused(t *testing.T) {
	c := start(t).login()
	for _, h := range [][]string{{"Sec-Fetch-Site", "cross-site"}, {"Origin", "https://evil.test"}} {
		if status, body, _ := c.do("POST", "/api/monitors", settings(""), h...); status != 403 || !strings.Contains(body, "BAD_ORIGIN") {
			t.Errorf("%v : %d %s", h, status, body)
		}
	}
	if status, _, _ := c.do("POST", "/api/monitors", settings(""), "Origin", c.base); status != 201 {
		t.Errorf("même origine : %d", status)
	}
}

func TestMonitorValidation(t *testing.T) {
	c := start(t).login()
	for change, field := range map[string]string{
		`{"name":"  "}`: "name", `{"url":"ftp://x.fr"}`: "url", `{"url":"https://"}`: "url", `{"url":"javascript:alert(1)"}`: "url",
		`{"url":"https://user:pw@x.fr"}`: "url", `{"intervalS":5}`: "intervalS", `{"timeoutMs":60000}`: "timeoutMs",
		`{"expectedStatus":99}`: "expectedStatus", `{"failureThreshold":0}`: "failureThreshold",
	} {
		if status, body, _ := c.do("POST", "/api/monitors", settings(change)); status != 400 || !strings.Contains(body, `"field":"`+field+`"`) {
			t.Errorf("%s : %d %s", change, status, body)
		}
	}
	for _, body := range []string{"{", `{"inconnu":1}`, `{"name":"` + strings.Repeat("a", 20_000) + `"}`} {
		if status, _, _ := c.do("POST", "/api/monitors", body); status != 400 {
			t.Errorf("corps invalide accepté : %d", status)
		}
	}
	if status, _, _ := c.do("POST", "/api/monitors", settings(""), "Content-Type", "text/plain"); status != 415 {
		t.Errorf("type de contenu : %d", status)
	}
}

func TestMonitorLifecycle(t *testing.T) {
	c := start(t).login()
	if status, body, _ := c.do("POST", "/api/monitors", settings("")); status != 201 || !strings.Contains(body, `"state":"pending"`) {
		t.Fatalf("%d %s", status, body)
	}
	if status, body, _ := c.do("PUT", "/api/monitors/1", settings(`{"name":"Renommé"}`)); status != 200 || !strings.Contains(body, "Renommé") {
		t.Errorf("%d %s", status, body)
	}
	if status, _, _ := c.do("POST", "/api/monitors/1/check", ""); status != 202 {
		t.Errorf("vérification : %d", status)
	}
	if status, body, _ := c.do("GET", "/api/monitors/1/history?range=24h", ""); status != 200 || !strings.Contains(body, `"buckets":[]`) {
		t.Errorf("%d %s", status, body)
	}
	for path, want := range map[string]int{"/api/monitors/1/history?range=2y": 400, "/api/monitors/9/history?range=24h": 404, "/api/monitors/abc/history?range=24h": 404, "/api/rien": 404} {
		if status, _, _ := c.do("GET", path, ""); status != want {
			t.Errorf("%s : %d, attendu %d", path, status, want)
		}
	}
	if status, _, _ := c.do("DELETE", "/api/monitors/1", ""); status != 204 {
		t.Errorf("suppression : %d", status)
	}
	if status, _, _ := c.do("DELETE", "/api/monitors/1", ""); status != 404 {
		t.Errorf("seconde suppression : %d", status)
	}
}

func TestPublicStatusRevealsOnlyPublicFacts(t *testing.T) {
	c := start(t).login()
	c.do("POST", "/api/monitors", settings(""))
	c.do("POST", "/api/monitors", settings(`{"name":"Interne","public":false}`))
	c.do("POST", "/api/monitors", settings(`{"name":"Suspendu","paused":true}`))
	m, err := c.st.Monitor(t.Context(), 1)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := c.st.Record(t.Context(), m, store.Result{At: time.Now(), Error: "Erreur confidentielle"}); err != nil {
		t.Fatal(err)
	}
	status, body, _ := (&client{t, &http.Client{}, c.base, c.st, c.hub}).do("GET", "/api/status", "")
	if status != 200 || !strings.Contains(body, `"name":"Site"`) || !strings.Contains(body, `"state":"down"`) || !strings.Contains(body, `"uptime":0`) || strings.Contains(body, `"incidentSince":null`) {
		t.Errorf("%d %s", status, body)
	}
	for _, secret := range []string{"Interne", "Suspendu", "site.test", "confidentielle"} {
		if strings.Contains(body, secret) {
			t.Errorf("la page publique divulgue %q", secret)
		}
	}
	// Dépublier prend effet tout de suite, malgré le cache.
	c.do("PUT", "/api/monitors/1", settings(`{"public":false}`))
	if _, body, _ := c.do("GET", "/api/status", ""); !strings.Contains(body, `"monitors":[]`) {
		t.Errorf("sonde dépubliée encore visible : %s", body)
	}
}

func TestEventsStream(t *testing.T) {
	c := start(t).login()
	res, err := c.http.Get(c.base + "/api/events")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	lines := bufio.NewScanner(res.Body)
	lines.Scan() // « retry » : l'abonnement est en place
	c.hub.Publish(42)
	timeout := time.AfterFunc(5*time.Second, func() { res.Body.Close() })
	defer timeout.Stop()
	for lines.Scan() {
		if lines.Text() == "data: 42" {
			return
		}
	}
	t.Fatal("événement non reçu")
}

func TestWebAssetsAndFallback(t *testing.T) {
	c := start(t)
	for _, path := range []string{"/", "/sondes/3", "/status", "/assets", "/../../etc/passwd"} {
		status, body, h := c.do("GET", path, "")
		if status != 200 || !strings.Contains(body, "Vigie") || !strings.Contains(h.Get("Content-Security-Policy"), "default-src 'self'") {
			t.Errorf("%s : %d %s", path, status, body)
		}
	}
	if _, _, h := c.do("GET", "/assets/app.js", ""); !strings.Contains(h.Get("Cache-Control"), "immutable") {
		t.Errorf("cache des ressources : %q", h.Get("Cache-Control"))
	}
}
