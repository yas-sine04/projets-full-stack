// Vigie surveille des sites web et prévient en cas de panne.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strconv"
	"sync"
	"syscall"
	"time"

	"vigie/internal/engine"
	"vigie/internal/httpapi"
	"vigie/internal/notify"
	"vigie/internal/probe"
	"vigie/internal/store"
	"vigie/web"
)

type config struct {
	addr, dbPath, password, webhookURL, webhookSecret string
	secureCookie, allowPrivate                        bool
}

func loadConfig(getenv func(string) string) (config, error) {
	var errs []error
	text := func(name, fallback string) string {
		if v := getenv(name); v != "" {
			return v
		}
		return fallback
	}
	flag := func(name string) bool {
		v, err := strconv.ParseBool(text(name, "false"))
		if err != nil {
			errs = append(errs, fmt.Errorf("%s doit valoir true ou false", name))
		}
		return v
	}
	c := config{
		addr:          text("VIGIE_ADDR", ":8080"),
		dbPath:        text("VIGIE_DB", "vigie.db"),
		password:      getenv("VIGIE_PASSWORD"),
		webhookURL:    getenv("VIGIE_WEBHOOK_URL"),
		webhookSecret: getenv("VIGIE_WEBHOOK_SECRET"),
		secureCookie:  flag("VIGIE_SECURE_COOKIE"),
		allowPrivate:  flag("VIGIE_ALLOW_PRIVATE"),
	}
	if len(c.password) < 10 {
		errs = append(errs, errors.New("VIGIE_PASSWORD doit contenir au moins 10 caractères"))
	}
	if c.webhookURL != "" {
		if u, err := url.Parse(c.webhookURL); err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
			errs = append(errs, errors.New("VIGIE_WEBHOOK_URL n'est pas une adresse valide"))
		}
		if len(c.webhookSecret) < 16 {
			errs = append(errs, errors.New("VIGIE_WEBHOOK_SECRET doit contenir au moins 16 caractères"))
		}
	}
	return c, errors.Join(errs...)
}

func main() {
	if err := run(); err != nil {
		slog.Error("arrêt", "err", err)
		os.Exit(1)
	}
}

func run() error {
	cfg, err := loadConfig(os.Getenv)
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	st, err := store.Open(cfg.dbPath, cfg.webhookURL != "")
	if err != nil {
		return err
	}
	defer st.Close()

	hub := engine.NewHub()
	eng := &engine.Engine{Store: st, Prober: probe.New(cfg.allowPrivate), Hub: hub, Workers: 20, Retention: 31 * 24 * time.Hour, Tick: 250 * time.Millisecond}
	var background sync.WaitGroup
	background.Go(func() { eng.Run(ctx) })
	if cfg.webhookURL != "" {
		n := &notify.Notifier{Store: st, URL: cfg.webhookURL, Secret: cfg.webhookSecret, Client: &http.Client{Timeout: 10 * time.Second}, Tick: time.Second}
		background.Go(func() { n.Run(ctx) })
	}

	api := &httpapi.Server{Store: st, Hub: hub, Password: cfg.password, SecureCookie: cfg.secureCookie, Web: web.Files(), Done: ctx.Done()}
	srv := &http.Server{
		Addr: cfg.addr, Handler: api.Handler(),
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 30 * time.Second, IdleTimeout: 2 * time.Minute,
	}
	failed := make(chan error, 1)
	go func() { failed <- srv.ListenAndServe() }()
	slog.Info("Vigie démarrée", "addr", cfg.addr)

	select {
	case err = <-failed:
		stop()
	case <-ctx.Done():
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		err = srv.Shutdown(shutdown)
	}
	background.Wait()
	return err
}
