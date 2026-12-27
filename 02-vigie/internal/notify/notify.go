// Package notify livre les notifications d'incident à un webhook, avec signature et reprises.
package notify

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"

	"vigie/internal/store"
)

const MaxAttempts = 8

type Notifier struct {
	Store  *store.Store
	URL    string
	Secret string
	Client *http.Client
	Tick   time.Duration
}

// Sign calcule la signature « sha256=… » de « horodatage.corps ». L'horodatage signé permet
// au destinataire de rejeter la réémission d'un ancien message.
func Sign(secret, timestamp, body string) string {
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(timestamp + "." + body))
	return "sha256=" + hex.EncodeToString(mac.Sum(nil))
}

// Backoff donne l'attente avant la tentative suivante : 10 s, 20 s, 40 s… plafonnée à une heure.
func Backoff(attempts int) time.Duration {
	return min(10*time.Second<<min(max(attempts-1, 0), 20), time.Hour)
}

func (n *Notifier) Run(ctx context.Context) {
	tick := time.NewTicker(n.Tick)
	defer tick.Stop()
	for {
		if err := n.Flush(ctx, time.Now()); err != nil && ctx.Err() == nil {
			slog.Error("notifications", "err", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
	}
}

// Flush tente de livrer les messages échus. La livraison est assurée « au moins une fois » :
// l'en-tête X-Vigie-Delivery, stable d'une tentative à l'autre, permet d'écarter les doublons.
func (n *Notifier) Flush(ctx context.Context, now time.Time) error {
	messages, err := n.Store.DueMessages(ctx, now, 20)
	if err != nil {
		return err
	}
	for _, m := range messages {
		sendErr := n.send(ctx, m, now)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if sendErr == nil {
			err = n.Store.MarkDelivered(ctx, m.ID, now)
		} else {
			attempts := m.Attempts + 1
			var retry *time.Time
			if attempts < MaxAttempts {
				t := now.Add(Backoff(attempts))
				retry = &t
			}
			slog.Warn("webhook en échec", "message", m.ID, "tentative", attempts, "abandon", retry == nil, "err", sendErr)
			err = n.Store.MarkFailed(ctx, m.ID, sendErr.Error(), now, retry)
		}
		if err != nil {
			return err
		}
	}
	return nil
}

func (n *Notifier) send(ctx context.Context, m store.Message, now time.Time) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, n.URL, strings.NewReader(m.Payload))
	if err != nil {
		return err
	}
	timestamp := strconv.FormatInt(now.Unix(), 10)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Vigie-Delivery", strconv.FormatInt(m.ID, 10))
	req.Header.Set("X-Vigie-Timestamp", timestamp)
	req.Header.Set("X-Vigie-Signature", Sign(n.Secret, timestamp, m.Payload))
	resp, err := n.Client.Do(req)
	if err != nil {
		return err
	}
	resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode > 299 {
		return fmt.Errorf("réponse HTTP %d", resp.StatusCode)
	}
	return nil
}
