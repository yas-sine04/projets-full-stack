# Créneau

Réservation de salles de réunion : planning du jour, réservations simples ou hebdomadaires, gestion des salles.

## Lancer

Avec Docker : `cp .env.example .env`, remplir les valeurs, `docker compose up --build`, puis ouvrir <http://localhost:3001>.

Sans Docker (Node 22, PostgreSQL 16) :

```bash
export DATABASE_URL=postgres://postgres:postgres@localhost:5432/creneau
createdb -h localhost -U postgres creneau
npm ci --prefix server && npm ci --prefix web
npm run seed --prefix server                                    # données et comptes de démonstration
APP_ORIGIN=http://localhost:5173 npm run dev --prefix server    # premier terminal
npm run dev --prefix web                                        # second terminal, puis http://localhost:5173
```

## Tester

`TEST_DATABASE_URL` désigne un serveur PostgreSQL où créer des bases jetables
(par défaut `postgres://postgres:postgres@localhost:5432/postgres`).

```bash
npm test --prefix server
npm test --prefix web
npm run build --prefix server && npm run build --prefix web && npm ci --prefix e2e
(cd e2e && npx playwright install chromium && npm test)
```

## Choix de conception

- **Pas de double réservation.** Une contrainte d'exclusion PostgreSQL (`EXCLUDE USING gist` sur la salle et l'intervalle)
  l'interdit en base, quel que soit le code qui écrit. Un verrou sur la salle met en plus les demandes en file, ce qui
  évite les interblocages et permet d'indiquer précisément les dates en conflit.
- **Quota exact.** Le verrou sur l'utilisateur empêche de dépasser la limite avec des demandes parallèles.
- **Heure locale.** L'API reçoit une date et une heure locales, et PostgreSQL les convertit. Une réunion hebdomadaire à
  10 h reste à 10 h après un changement d'heure. Les salles n'ouvrent pas avant 4 h, donc aucune heure n'est ambiguë.
- **Séries atomiques.** Une série est créée entièrement ou pas du tout.
- **Sécurité.** Mots de passe scrypt, jetons de session hachés en base, cookie `HttpOnly` et `SameSite=Lax`, contrôle de
  l'origine des écritures, limitation des connexions, CSP.

## Limites

- Le compteur de tentatives de connexion est en mémoire : il est propre à chaque instance.
- L'inscription est ouverte et l'adresse e-mail n'est pas vérifiée.
- Modifier une réservation revient à l'annuler puis à la recréer.
- Changer les horaires d'une salle ne touche pas aux réservations existantes.
