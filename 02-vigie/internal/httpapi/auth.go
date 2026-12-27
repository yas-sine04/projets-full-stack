package httpapi

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"net"
	"net/http"
	"sync"
	"time"
)

const (
	cookieName  = "vigie_session"
	sessionLife = 7 * 24 * time.Hour
)

// limiter borne le nombre d'échecs de connexion par adresse et par minute.
type limiter struct {
	mu     sync.Mutex
	max    int
	window time.Time
	counts map[string]int
}

// attempt compte une tentative et indique si elle est permise.
func (l *limiter) attempt(key string, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if now.Sub(l.window) >= time.Minute {
		l.window, l.counts = now, map[string]int{}
	}
	if l.counts[key] >= l.max {
		return false
	}
	l.counts[key]++
	return true
}

func (l *limiter) reset(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.counts, key)
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) error {
	var body struct {
		Password string `json:"password"`
	}
	if err := decode(r, &body); err != nil {
		return err
	}
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	if !s.logins.attempt(ip, time.Now()) {
		return apiError{http.StatusTooManyRequests, "RATE_LIMITED", "Trop de tentatives. Réessayez dans une minute.", ""}
	}
	got, want := sha256.Sum256([]byte(body.Password)), sha256.Sum256([]byte(s.Password))
	if subtle.ConstantTimeCompare(got[:], want[:]) != 1 {
		return apiError{http.StatusUnauthorized, "BAD_CREDENTIALS", "Mot de passe incorrect.", "password"}
	}
	s.logins.reset(ip)

	token := rand.Text()
	hash := sha256.Sum256([]byte(token))
	if err := s.Store.AddSession(r.Context(), hash[:], time.Now().Add(sessionLife)); err != nil {
		return err
	}
	http.SetCookie(w, s.cookie(token, int(sessionLife.Seconds())))
	w.WriteHeader(http.StatusNoContent)
	return nil
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) error {
	if c, err := r.Cookie(cookieName); err == nil {
		hash := sha256.Sum256([]byte(c.Value))
		if err := s.Store.DeleteSession(r.Context(), hash[:]); err != nil {
			return err
		}
	}
	http.SetCookie(w, s.cookie("", -1))
	w.WriteHeader(http.StatusNoContent)
	return nil
}

func (s *Server) cookie(value string, maxAge int) *http.Cookie {
	return &http.Cookie{Name: cookieName, Value: value, Path: "/", MaxAge: maxAge, HttpOnly: true, Secure: s.SecureCookie, SameSite: http.SameSiteLaxMode}
}

func (s *Server) authenticated(next handler) handler {
	return func(w http.ResponseWriter, r *http.Request) error {
		if c, err := r.Cookie(cookieName); err == nil {
			hash := sha256.Sum256([]byte(c.Value))
			ok, err := s.Store.HasSession(r.Context(), hash[:], time.Now())
			if err != nil {
				return err
			}
			if ok {
				return next(w, r)
			}
		}
		return apiError{http.StatusUnauthorized, "UNAUTHENTICATED", "Connectez-vous pour continuer.", ""}
	}
}
