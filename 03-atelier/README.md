# Atelier

Tableaux de tâches partagés : chacun voit les changements des autres en direct. Rôles propriétaire, éditeur et lecteur,
journal d'activité, recherche.

## Lancer

Avec Docker : `cp .env.example .env`, remplir `POSTGRES_PASSWORD`, `docker compose up --build`, puis ouvrir <http://localhost:8000>.

Sans Docker (Python 3.13, Node 22, PostgreSQL 16) :

```bash
createdb -h localhost -U postgres atelier
npm ci --prefix web && npm run build --prefix web
cd api
python3.13 -m venv .venv && .venv/bin/pip install -e '.[dev]'
export DATABASE_URL=postgresql://postgres:postgres@localhost:5432/atelier WEB_DIR=../web/dist
.venv/bin/alembic upgrade head
.venv/bin/uvicorn --factory app.main:create_app
```

## Tester

`TEST_DATABASE_URL` désigne un serveur PostgreSQL où créer des bases jetables
(par défaut `postgresql://postgres:postgres@localhost:5432/postgres`).

```bash
(cd api && .venv/bin/ruff check . && .venv/bin/mypy && .venv/bin/pytest)
npm test --prefix web && npm run build --prefix web
npm ci --prefix e2e && (cd e2e && npx playwright install chromium && npm test)
```

Les tests d'API démarrent deux instances sur une même base, pour vérifier que les événements passent de l'une à l'autre.

## Choix de conception

- **Un journal numéroté par tableau.** Chaque écriture verrouille le tableau, le modifie et ajoute un événement au numéro
  suivant. L'ordre est donc total et sans trou.
- **Plusieurs serveurs sans Redis.** `NOTIFY` réveille chaque instance, qui lit en base les événements manquants. Une
  notification perdue ou en double est sans conséquence.
- **Reconnexion exacte.** Le navigateur se reconnecte en donnant son dernier numéro et reçoit la suite.
- **Affichage immédiat sans divergence** (`web/src/sync.ts`). L'état confirmé n'évolue que par les événements ordonnés ; les
  actions locales en attente sont rejouées par-dessus. Un refus les fait disparaître.
- **Éditions concurrentes.** Une carte porte un numéro de version. Deux éditions de champs différents fusionnent ; sur un
  même champ, l'interface montre les deux valeurs et demande de choisir.
- **Intégrité en base.** Des clés étrangères composites garantissent qu'une carte reste dans son tableau et n'est confiée
  qu'à un de ses membres.
- **Sécurité.** Argon2id, sessions révocables, contrôle de l'origine des écritures et des WebSockets, accès coupé dès qu'un
  membre est retiré.

## Limites

- Les écritures d'un même tableau passent l'une après l'autre, choix adapté à une équipe et non à des milliers d'éditeurs.
- On n'invite que des personnes ayant déjà un compte.
- Le glisser-déposer natif ne fonctionne pas sur la plupart des écrans tactiles : la fiche d'une carte permet d'y changer
  sa colonne. Au clavier, Alt + flèches déplace la carte sélectionnée.
- Le compteur de tentatives de connexion est propre à chaque instance.
