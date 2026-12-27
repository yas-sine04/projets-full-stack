package probe

import (
	"net/http"
	"net/http/httptest"
	"net/netip"
	"strings"
	"testing"
	"time"

	"vigie/internal/store"
)

func TestIsPublic(t *testing.T) {
	for ip, want := range map[string]bool{
		"93.184.216.34": true, "2606:4700::1111": true, "172.32.0.1": true,
		"127.0.0.1": false, "10.1.2.3": false, "172.16.0.1": false, "192.168.1.1": false, "169.254.169.254": false,
		"0.0.0.0": false, "0.1.2.3": false, "100.64.0.1": false, "198.18.0.1": false, "224.0.0.1": false, "255.255.255.255": false,
		"::1": false, "::": false, "fe80::1": false, "fd00::1": false, "::ffff:127.0.0.1": false, "::ffff:10.0.0.1": false, "64:ff9b::7f00:1": false, "2002:7f00:1::": false,
	} {
		if got := IsPublic(netip.MustParseAddr(ip)); got != want {
			t.Errorf("IsPublic(%s) = %v", ip, got)
		}
	}
}

func site(t *testing.T) *httptest.Server {
	mux := http.NewServeMux()
	mux.HandleFunc("/ok", func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte("Bienvenue")) })
	mux.HandleFunc("/500", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(500) })
	mux.HandleFunc("/lent", func(_ http.ResponseWriter, r *http.Request) { <-r.Context().Done() })
	mux.HandleFunc("/redirige", func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, "/ok", 302) })
	mux.HandleFunc("/boucle", func(w http.ResponseWriter, r *http.Request) { http.Redirect(w, r, "/boucle", 302) })
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return srv
}

func TestCheck(t *testing.T) {
	srv, p := site(t), New(true)
	closed := httptest.NewServer(nil)
	closed.Close()
	tls := httptest.NewTLSServer(nil)
	t.Cleanup(tls.Close)

	for _, c := range []struct {
		name, url, keyword string
		status             int
		wantErr            string
	}{
		{"succès", srv.URL + "/ok", "", 0, ""},
		{"texte présent", srv.URL + "/ok", "Bienvenue", 0, ""},
		{"texte absent", srv.URL + "/ok", "Erreur", 0, "Texte attendu absent de la page"},
		{"erreur serveur", srv.URL + "/500", "", 0, "Code HTTP 500"},
		{"erreur attendue", srv.URL + "/500", "", 500, ""},
		{"code inattendu", srv.URL + "/ok", "", 204, "Code HTTP 200 au lieu de 204"},
		{"redirection suivie", srv.URL + "/redirige", "", 200, ""},
		{"boucle de redirections", srv.URL + "/boucle", "", 0, "Connexion impossible"},
		{"trop lent", srv.URL + "/lent", "", 0, "Délai dépassé"},
		{"connexion refusée", closed.URL, "", 0, "Connexion refusée"},
		{"certificat inconnu", tls.URL, "", 0, "Certificat TLS invalide"},
	} {
		t.Run(c.name, func(t *testing.T) {
			t.Parallel()
			timeout := 10_000 // large : seule la page lente doit pouvoir l'atteindre, même sur une machine chargée
			if strings.HasSuffix(c.url, "/lent") {
				timeout = 200
			}
			r := p.Check(t.Context(), store.Monitor{Settings: store.Settings{URL: c.url, Keyword: c.keyword, ExpectedStatus: c.status, TimeoutMS: timeout}})
			if r.OK != (c.wantErr == "") || r.Error != c.wantErr {
				t.Errorf("obtenu ok=%v %q, attendu %q", r.OK, r.Error, c.wantErr)
			}
			if r.Latency <= 0 || r.Latency > 10*time.Second {
				t.Errorf("latence invraisemblable : %v", r.Latency)
			}
		})
	}
}

func TestInternalAddressesAreRefused(t *testing.T) {
	srv, p := site(t), New(false)
	for _, url := range []string{srv.URL + "/ok", strings.Replace(srv.URL, "127.0.0.1", "localhost", 1) + "/ok"} {
		r := p.Check(t.Context(), store.Monitor{Settings: store.Settings{URL: url, TimeoutMS: 2000}})
		if r.OK || r.Error != "Adresse réseau interne refusée" {
			t.Errorf("%s : ok=%v %q", url, r.OK, r.Error)
		}
	}
}
