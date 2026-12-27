package httpapi

import (
	"net/http"
	"net/url"
	"strings"
	"unicode/utf8"

	"vigie/internal/store"
)

func invalid(field, message string) error {
	return apiError{http.StatusBadRequest, "INVALID_INPUT", message, field}
}

// normalize nettoie et vérifie les réglages reçus.
func normalize(c store.Settings) (store.Settings, error) {
	c.Name, c.URL = strings.TrimSpace(c.Name), strings.TrimSpace(c.URL)
	if n := utf8.RuneCountInString(c.Name); n < 1 || n > 80 {
		return c, invalid("name", "Le nom doit contenir entre 1 et 80 caractères.")
	}
	u, err := url.Parse(c.URL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || len(c.URL) > 2000 {
		return c, invalid("url", "Saisissez une adresse complète, par exemple https://exemple.fr.")
	}
	if u.User != nil {
		return c, invalid("url", "L'adresse ne doit pas contenir d'identifiants.")
	}
	if c.IntervalS < 30 || c.IntervalS > 86400 {
		return c, invalid("intervalS", "L'intervalle doit être compris entre 30 secondes et 24 heures.")
	}
	if c.TimeoutMS < 500 || c.TimeoutMS > 30000 {
		return c, invalid("timeoutMs", "Le délai doit être compris entre 0,5 et 30 secondes.")
	}
	if c.ExpectedStatus != 0 && (c.ExpectedStatus < 200 || c.ExpectedStatus > 599) {
		return c, invalid("expectedStatus", "Le code attendu doit être compris entre 200 et 599.")
	}
	if len(c.Keyword) > 200 {
		return c, invalid("keyword", "Le texte attendu est trop long.")
	}
	if c.FailureThreshold < 1 || c.FailureThreshold > 10 {
		return c, invalid("failureThreshold", "Le seuil doit être compris entre 1 et 10 échecs.")
	}
	return c, nil
}
