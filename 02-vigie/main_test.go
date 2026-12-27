package main

import "testing"

func TestLoadConfig(t *testing.T) {
	good := map[string]string{"VIGIE_PASSWORD": "0123456789"}
	with := func(kv ...string) map[string]string {
		m := map[string]string{}
		for k, v := range good {
			m[k] = v
		}
		for i := 0; i < len(kv); i += 2 {
			m[kv[i]] = kv[i+1]
		}
		return m
	}
	for name, c := range map[string]struct {
		env map[string]string
		ok  bool
	}{
		"minimale":                 {good, true},
		"mot de passe absent":      {nil, false},
		"mot de passe court":       {with("VIGIE_PASSWORD", "court"), false},
		"webhook complet":          {with("VIGIE_WEBHOOK_URL", "https://x.fr/h", "VIGIE_WEBHOOK_SECRET", "0123456789abcdef"), true},
		"webhook sans secret":      {with("VIGIE_WEBHOOK_URL", "https://x.fr/h"), false},
		"webhook invalide":         {with("VIGIE_WEBHOOK_URL", "x.fr", "VIGIE_WEBHOOK_SECRET", "0123456789abcdef"), false},
		"booléen mal orthographié": {with("VIGIE_SECURE_COOKIE", "oui"), false},
	} {
		if _, err := loadConfig(func(k string) string { return c.env[k] }); (err == nil) != c.ok {
			t.Errorf("%s : %v", name, err)
		}
	}
}
