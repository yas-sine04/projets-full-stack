// Package httpapi expose l'API JSON, le flux d'événements et l'interface web.
package httpapi

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"mime"
	"net/http"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"vigie/internal/engine"
	"vigie/internal/store"
)

type Server struct {
	Store        *store.Store
	Hub          *engine.Hub
	Password     string
	SecureCookie bool
	Web          fs.FS
	// Done est fermé à l'arrêt du service, pour libérer les flux d'événements ouverts.
	Done <-chan struct{}

	logins limiter
	status statusCache
}

type apiError struct {
	status  int
	Code    string `json:"code"`
	Message string `json:"message"`
	Field   string `json:"field,omitempty"`
}

func (e apiError) Error() string { return e.Message }

type handler func(http.ResponseWriter, *http.Request) error

func (s *Server) Handler() http.Handler {
	s.logins.max = 10
	mux := http.NewServeMux()
	public := func(pattern string, h handler) { mux.Handle(pattern, wrap(h)) }
	private := func(pattern string, h handler) { mux.Handle(pattern, wrap(s.authenticated(h))) }

	public("GET /api/health", func(w http.ResponseWriter, r *http.Request) error {
		if err := s.Store.Ping(r.Context()); err != nil {
			return err
		}
		return reply(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	public("GET /api/status", s.publicStatus)
	public("POST /api/login", s.login)
	public("POST /api/logout", s.logout)
	private("GET /api/session", func(w http.ResponseWriter, _ *http.Request) error {
		w.WriteHeader(http.StatusNoContent)
		return nil
	})
	private("GET /api/events", s.events)
	private("GET /api/monitors", s.list)
	private("POST /api/monitors", s.create)
	private("PUT /api/monitors/{id}", s.update)
	private("DELETE /api/monitors/{id}", s.remove)
	private("POST /api/monitors/{id}/check", s.checkNow)
	private("GET /api/monitors/{id}/history", s.history)
	public("/api/", func(http.ResponseWriter, *http.Request) error { return errNotFound })
	mux.Handle("/", s.web())

	// Refuse les écritures venant d'un autre site (Sec-Fetch-Site ou Origin).
	csrf := http.NewCrossOriginProtection()
	csrf.SetDenyHandler(wrap(func(http.ResponseWriter, *http.Request) error {
		return apiError{http.StatusForbidden, "BAD_ORIGIN", "Origine de la requête refusée.", ""}
	}))
	return secureHeaders(csrf.Handler(mux))
}

var errNotFound = apiError{http.StatusNotFound, "NOT_FOUND", "Ressource introuvable.", ""}

func wrap(h handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		err := h(w, r)
		if err == nil || r.Context().Err() != nil {
			return
		}
		var known apiError
		switch {
		case errors.As(err, &known):
		case errors.Is(err, store.ErrNotFound):
			known = errNotFound
		default:
			slog.Error("requête", "method", r.Method, "path", r.URL.Path, "err", err)
			known = apiError{http.StatusInternalServerError, "INTERNAL", "Une erreur inattendue est survenue.", ""}
		}
		_ = reply(w, known.status, known)
	})
}

func reply(w http.ResponseWriter, status int, body any) error {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body) // le client est parti : rien à faire de plus
	return nil
}

func decode(r *http.Request, into any) error {
	if t, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type")); t != "application/json" {
		return apiError{http.StatusUnsupportedMediaType, "BAD_REQUEST", "Le corps doit être en JSON.", ""}
	}
	dec := json.NewDecoder(http.MaxBytesReader(nil, r.Body, 16<<10))
	dec.DisallowUnknownFields()
	if err := dec.Decode(into); err != nil {
		return apiError{http.StatusBadRequest, "BAD_REQUEST", "Requête invalide.", ""}
	}
	return nil
}

func pathID(r *http.Request) (int64, error) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		return 0, errNotFound
	}
	return id, nil
}

type monitorView struct {
	store.Monitor
	store.Summary
}

func (s *Server) list(w http.ResponseWriter, r *http.Request) error {
	monitors, err := s.Store.Monitors(r.Context())
	if err != nil {
		return err
	}
	views := make([]monitorView, len(monitors))
	for i, m := range monitors {
		summary, err := s.Store.Summarize(r.Context(), m.ID, time.Now().Add(-24*time.Hour), 40)
		if err != nil {
			return err
		}
		views[i] = monitorView{m, summary}
	}
	return reply(w, http.StatusOK, map[string]any{"monitors": views})
}

func (s *Server) create(w http.ResponseWriter, r *http.Request) error {
	var in store.Settings
	if err := decode(r, &in); err != nil {
		return err
	}
	in, err := normalize(in)
	if err != nil {
		return err
	}
	m, err := s.Store.CreateMonitor(r.Context(), in, time.Now())
	if err != nil {
		return err
	}
	s.changed(m.ID)
	return reply(w, http.StatusCreated, m)
}

func (s *Server) update(w http.ResponseWriter, r *http.Request) error {
	id, err := pathID(r)
	if err != nil {
		return err
	}
	var in store.Settings
	if err := decode(r, &in); err != nil {
		return err
	}
	if in, err = normalize(in); err != nil {
		return err
	}
	m, err := s.Store.UpdateMonitor(r.Context(), id, in, time.Now())
	if err != nil {
		return err
	}
	s.changed(id)
	return reply(w, http.StatusOK, m)
}

func (s *Server) remove(w http.ResponseWriter, r *http.Request) error {
	id, err := pathID(r)
	if err != nil {
		return err
	}
	if err := s.Store.DeleteMonitor(r.Context(), id); err != nil {
		return err
	}
	s.changed(id)
	w.WriteHeader(http.StatusNoContent)
	return nil
}

func (s *Server) changed(id int64) {
	s.status.clear()
	s.Hub.Publish(id)
}

func (s *Server) checkNow(w http.ResponseWriter, r *http.Request) error {
	id, err := pathID(r)
	if err != nil {
		return err
	}
	if err := s.Store.CheckNow(r.Context(), id, time.Now()); err != nil {
		return err
	}
	w.WriteHeader(http.StatusAccepted)
	return nil
}

var ranges = map[string]struct{ span, step time.Duration }{
	"1h":  {time.Hour, time.Minute},
	"24h": {24 * time.Hour, 15 * time.Minute},
	"7d":  {7 * 24 * time.Hour, 2 * time.Hour},
	"30d": {30 * 24 * time.Hour, 8 * time.Hour},
}

func (s *Server) history(w http.ResponseWriter, r *http.Request) error {
	id, err := pathID(r)
	if err != nil {
		return err
	}
	span, ok := ranges[r.URL.Query().Get("range")]
	if !ok {
		return invalid("range", "Période inconnue.")
	}
	if _, err := s.Store.Monitor(r.Context(), id); err != nil {
		return err
	}
	// Bornes alignées sur les tranches : le découpage ne glisse pas d'une requête à l'autre.
	to := time.Now().Truncate(span.step).Add(span.step)
	from := to.Add(-span.span)
	buckets, err := s.Store.History(r.Context(), id, from, to, span.step)
	if err != nil {
		return err
	}
	incidents, err := s.Store.Incidents(r.Context(), id, 20)
	if err != nil {
		return err
	}
	return reply(w, http.StatusOK, map[string]any{
		"from": from.UnixMilli(), "to": to.UnixMilli(), "stepMs": span.step.Milliseconds(), "buckets": buckets, "incidents": incidents,
	})
}

// events diffuse un signal à chaque changement ; le client recharge alors ses données.
func (s *Server) events(w http.ResponseWriter, r *http.Request) error {
	ch, unsubscribe := s.Hub.Subscribe()
	defer unsubscribe()
	rc := http.NewResponseController(w)
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")
	send := func(message string) error {
		if err := rc.SetWriteDeadline(time.Now().Add(10 * time.Second)); err != nil {
			return err
		}
		if _, err := fmt.Fprint(w, message); err != nil {
			return err
		}
		return rc.Flush()
	}
	alive := time.NewTicker(25 * time.Second)
	defer alive.Stop()
	message := "retry: 2000\n\n"
	for {
		if send(message) != nil {
			return nil // client déconnecté
		}
		select {
		case <-r.Context().Done():
			return nil
		case <-s.Done:
			return nil
		case id := <-ch:
			message = fmt.Sprintf("event: monitor\ndata: %d\n\n", id)
		case <-alive.C:
			message = ": actif\n\n"
		}
	}
}

// Page d'état publique : ni adresse surveillée ni message d'erreur technique.
type publicMonitor struct {
	Name          string      `json:"name"`
	State         store.State `json:"state"`
	Uptime        *float64    `json:"uptime"`
	Days          []publicDay `json:"days"`
	IncidentSince *int64      `json:"incidentSince"`
}
type publicDay struct {
	At     int64    `json:"at"`
	Uptime *float64 `json:"uptime"`
}

const publicDays = 30

// statusCache évite qu'un afflux de visiteurs pendant une panne ne recalcule 30 jours d'historique à chaque visite.
type statusCache struct {
	mu   sync.Mutex
	at   time.Time
	data []publicMonitor
}

func (c *statusCache) clear() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.at = time.Time{}
}

func (s *Server) publicStatus(w http.ResponseWriter, r *http.Request) error {
	s.status.mu.Lock()
	defer s.status.mu.Unlock()
	if now := time.Now(); now.Sub(s.status.at) > 10*time.Second {
		// Le résultat sert à tous : il ne doit pas dépendre du visiteur qui l'a déclenché.
		data, err := s.computeStatus(context.WithoutCancel(r.Context()), now)
		if err != nil {
			return err
		}
		s.status.data, s.status.at = data, now
	}
	return reply(w, http.StatusOK, map[string]any{"monitors": s.status.data, "updatedAt": s.status.at.UnixMilli()})
}

func (s *Server) computeStatus(ctx context.Context, now time.Time) ([]publicMonitor, error) {
	monitors, err := s.Store.Monitors(ctx)
	if err != nil {
		return nil, err
	}
	const day = 24 * time.Hour
	to := now.UTC().Truncate(day).Add(day)
	from := to.Add(-publicDays * day)
	out := []publicMonitor{}
	for _, m := range monitors {
		if !m.Public || m.Paused {
			continue
		}
		buckets, err := s.Store.History(ctx, m.ID, from, to, day)
		if err != nil {
			return nil, err
		}
		view := publicMonitor{Name: m.Name, State: m.State, Days: make([]publicDay, publicDays)}
		for i := range view.Days {
			view.Days[i].At = from.Add(time.Duration(i) * day).UnixMilli()
		}
		total, failed := 0, 0
		for _, b := range buckets {
			ratio := 1 - float64(b.Failed)/float64(b.Total)
			view.Days[(b.At-from.UnixMilli())/day.Milliseconds()].Uptime = &ratio
			total, failed = total+b.Total, failed+b.Failed
		}
		if total > 0 {
			ratio := 1 - float64(failed)/float64(total)
			view.Uptime = &ratio
		}
		if m.State == store.Down {
			incidents, err := s.Store.Incidents(ctx, m.ID, 1)
			if err != nil {
				return nil, err
			}
			if len(incidents) > 0 {
				view.IncidentSince = &incidents[0].StartedAt
			}
		}
		out = append(out, view)
	}
	return out, nil
}

// web sert l'interface ; toute adresse qui n'est pas un fichier renvoie l'application.
func (s *Server) web() http.Handler {
	files := http.FileServerFS(s.Web)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		name := strings.TrimPrefix(path.Clean(r.URL.Path), "/")
		if info, err := fs.Stat(s.Web, name); err != nil || info.IsDir() {
			w.Header().Set("Cache-Control", "no-cache")
			http.ServeFileFS(w, r, s.Web, "index.html")
			return
		}
		if strings.HasPrefix(name, "assets/") { // noms contenant une empreinte du contenu
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
		}
		files.ServeHTTP(w, r)
	})
}

func secureHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Referrer-Policy", "same-origin")
		next.ServeHTTP(w, r)
	})
}
