// Package probe effectue une vérification HTTP et la traduit en résultat lisible.
package probe

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"syscall"
	"time"

	"vigie/internal/store"
)

const (
	maxBody      = 1 << 20
	maxRedirects = 5
)

type Prober struct{ client *http.Client }

func New(allowPrivate bool) *Prober {
	return &Prober{client: &http.Client{
		Transport: &http.Transport{
			DialContext:            dialer(allowPrivate).DialContext,
			ForceAttemptHTTP2:      true,
			DisableKeepAlives:      true, // chaque mesure inclut la résolution, la connexion et TLS
			MaxResponseHeaderBytes: 64 << 10,
		},
		CheckRedirect: func(_ *http.Request, via []*http.Request) error {
			if len(via) > maxRedirects {
				return errors.New("trop de redirections")
			}
			return nil
		},
	}}
}

// Check mesure une sonde. Une panne du site n'est pas une erreur Go : elle figure dans le résultat.
func (p *Prober) Check(ctx context.Context, m store.Monitor) store.Result {
	ctx, cancel := context.WithTimeout(ctx, time.Duration(m.TimeoutMS)*time.Millisecond)
	defer cancel()
	start := time.Now()
	res := store.Result{At: start}
	fail := func(cause string) store.Result {
		res.Latency, res.Error = time.Since(start), cause
		return res
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, m.URL, nil)
	if err != nil {
		return fail("Adresse invalide")
	}
	req.Header.Set("User-Agent", "Vigie/1.0")
	resp, err := p.client.Do(req)
	if err != nil {
		return fail(explain(err))
	}
	defer resp.Body.Close()
	res.Status = resp.StatusCode
	if resp.TLS != nil && len(resp.TLS.PeerCertificates) > 0 {
		res.CertExpiresAt = &resp.TLS.PeerCertificates[0].NotAfter
	}

	body, err := io.ReadAll(io.LimitReader(resp.Body, maxBody))
	if err != nil {
		return fail(explain(err))
	}
	switch {
	case m.ExpectedStatus != 0 && resp.StatusCode != m.ExpectedStatus:
		return fail(fmt.Sprintf("Code HTTP %d au lieu de %d", resp.StatusCode, m.ExpectedStatus))
	case m.ExpectedStatus == 0 && (resp.StatusCode < 200 || resp.StatusCode > 299):
		return fail(fmt.Sprintf("Code HTTP %d", resp.StatusCode))
	case m.Keyword != "" && !bytes.Contains(body, []byte(m.Keyword)):
		return fail("Texte attendu absent de la page")
	}
	res.OK, res.Latency = true, time.Since(start)
	return res
}

func explain(err error) string {
	var (
		dns     *net.DNSError
		cert    *tls.CertificateVerificationError
		expired x509.CertificateInvalidError
		timeout net.Error
	)
	switch {
	case errors.Is(err, errPrivate):
		return "Adresse réseau interne refusée"
	case errors.As(err, &timeout) && timeout.Timeout():
		return "Délai dépassé"
	case errors.As(err, &dns):
		return "Nom de domaine introuvable"
	case errors.As(err, &expired) && expired.Reason == x509.Expired:
		return "Certificat TLS expiré"
	case errors.As(err, &cert):
		return "Certificat TLS invalide"
	case errors.Is(err, syscall.ECONNREFUSED):
		return "Connexion refusée"
	default:
		return "Connexion impossible"
	}
}
