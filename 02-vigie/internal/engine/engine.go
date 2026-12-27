// Package engine lance les vérifications échues et diffuse les changements.
package engine

import (
	"context"
	"log/slog"
	"sync"
	"time"

	"vigie/internal/store"
)

type Prober interface {
	Check(context.Context, store.Monitor) store.Result
}

type Engine struct {
	Store     *store.Store
	Prober    Prober
	Hub       *Hub
	Workers   int
	Retention time.Duration
	Tick      time.Duration
}

// Run tourne jusqu'à l'annulation de ctx, puis attend la fin des vérifications en cours.
func (e *Engine) Run(ctx context.Context) {
	slots := make(chan struct{}, e.Workers)
	var wg sync.WaitGroup
	defer wg.Wait()

	tick := time.NewTicker(e.Tick)
	defer tick.Stop()
	var lastPurge time.Time
	for {
		now := time.Now()
		if now.Sub(lastPurge) > time.Hour {
			lastPurge = now
			if err := e.Store.Purge(ctx, now.Add(-e.Retention), now); err != nil && ctx.Err() == nil {
				slog.Error("purge", "err", err)
			}
		}
		// On ne réserve que ce qui peut démarrer tout de suite. Délai maximal ≤ intervalle minimal
		// (validé à la saisie) : une même sonde n'est donc jamais vérifiée deux fois en parallèle par l'échéancier.
		if free := cap(slots) - len(slots); free > 0 {
			due, err := e.Store.Claim(ctx, now, free)
			if err != nil && ctx.Err() == nil {
				slog.Error("planification", "err", err)
			}
			for _, m := range due {
				slots <- struct{}{}
				wg.Go(func() {
					defer func() { <-slots }()
					e.check(ctx, m)
				})
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
	}
}

func (e *Engine) check(ctx context.Context, m store.Monitor) {
	result := e.Prober.Check(ctx, m)
	if ctx.Err() != nil {
		return // arrêt du service : l'échec mesuré serait le nôtre, pas celui du site
	}
	recorded, err := e.Store.Record(ctx, m, result)
	if err != nil {
		slog.Error("enregistrement", "monitor", m.ID, "err", err)
		return
	}
	if recorded {
		e.Hub.Publish(m.ID)
	}
}

// Hub diffuse aux navigateurs connectés l'identifiant des sondes modifiées.
type Hub struct {
	mu   sync.Mutex
	subs map[chan int64]struct{}
}

func NewHub() *Hub { return &Hub{subs: map[chan int64]struct{}{}} }

func (h *Hub) Subscribe() (<-chan int64, func()) {
	ch := make(chan int64, 64)
	h.mu.Lock()
	h.subs[ch] = struct{}{}
	h.mu.Unlock()
	return ch, func() {
		h.mu.Lock()
		delete(h.subs, ch)
		h.mu.Unlock()
	}
}

// Publish ne bloque jamais : un client trop lent perd un signal, que le suivant rattrape
// puisque chaque signal fait recharger l'état complet.
func (h *Hub) Publish(id int64) {
	h.mu.Lock()
	defer h.mu.Unlock()
	for ch := range h.subs {
		select {
		case ch <- id:
		default:
		}
	}
}
