# Vigie

Supervision de sites web : vérifications périodiques, incidents, historique de latence, alertes par webhook, page d'état publique.
Le tout tient dans un seul exécutable, interface comprise.

## Lancer

Avec Docker : `cp .env.example .env`, remplir `VIGIE_PASSWORD`, `docker compose up --build`, puis ouvrir <http://localhost:8080>.

Sans Docker (Go 1.27, Node 22) :

```bash
npm ci --prefix web && npm run build --prefix web
VIGIE_PASSWORD=choisir-un-mot-de-passe go run .
```

La page d'état publique est à l'adresse `/status`. Seules les sondes cochées « publiques » y figurent, sans leur adresse ni
le détail des erreurs.

## Tester

```bash
go vet ./... && go test -race ./...
npm test --prefix web
npm ci --prefix e2e && (cd e2e && npx playwright install chromium && npm test)
```

## Choix de conception

- **Ordonnanceur en base.** L'échéance de chaque sonde est enregistrée : un redémarrage n'oublie rien. Le nombre de
  vérifications simultanées est borné à 20.
- **Peu de fausses alertes.** Une panne n'est déclarée qu'après N échecs consécutifs. L'arrêt du service n'est jamais
  compté comme un échec du site, et une mesure lancée avant une modification de la sonde est ignorée.
- **Webhooks sans perte.** La notification est écrite dans la même transaction que l'incident, puis livrée avec 8 tentatives
  espacées. La livraison est « au moins une fois » : `X-Vigie-Delivery` permet d'écarter les doublons.
- **Protection SSRF.** Les adresses internes sont refusées au moment de la connexion, après la résolution DNS. Ni une
  redirection ni un DNS changeant ne contournent ce contrôle. `VIGIE_ALLOW_PRIVATE=true` l'enlève.
- **Direct par SSE.** Un signal à chaque mesure ; l'interface recharge alors son état, ce qui rend une perte sans conséquence.

## Vérifier un webhook

`X-Vigie-Signature` vaut `sha256=` suivi du HMAC-SHA256, en hexadécimal, de `X-Vigie-Timestamp` + `.` + corps brut, avec
`VIGIE_WEBHOOK_SECRET`. Comparer en temps constant et rejeter les horodatages trop anciens.

## Limites

- Une seule instance par base SQLite, et un seul compte d'administration.
- Les mesures sont conservées 31 jours.
- Derrière un proxy inverse, la limitation des connexions voit l'adresse du proxy et s'applique donc à tous les visiteurs ensemble.
- Mettre en pause une sonde en panne laisse son incident ouvert jusqu'à la reprise.
