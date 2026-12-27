# Seize projets full stack

| Projet | Sujet | Stack | Difficulté traitée |
|---|---|---|---|
| [Créneau](01-creneau) | Réservation de salles | TypeScript, Fastify, PostgreSQL, React | Aucune double réservation, même sous des demandes simultanées |
| [Vigie](02-vigie) | Supervision de sites web | Go, SQLite, React | Ordonnanceur concurrent, incidents, webhooks fiables et signés |
| [Atelier](03-atelier) | Kanban collaboratif | Python, FastAPI, PostgreSQL, WebSocket, React | État identique pour tous, en direct, sur plusieurs serveurs |
| [Comptoir](04-comptoir) | Boutique en ligne | Java 21, Spring Boot, PostgreSQL, React | Ni survente, ni commande en double, paiement signé et rejouable |
| [Tournée](05-tournee) | Tournées de livraison | Java 21, Quarkus, PostgreSQL, SSE, React | Solveur d'optimisation maison, calcul en arrière-plan suivi en direct |
| [Guichet](06-guichet) | Support client multi-organisation | Java 21, Spring Boot, PostgreSQL, Thymeleaf, htmx | Isolation des clients dans la base elle-même, délais en heures ouvrées, pages utilisables sans JavaScript |
| [Carreau](07-carreau) | Tableur collaboratif | Java 21, Javalin, PostgreSQL, WebSocket, React | Moteur de formules maison, modifications simultanées fusionnées, rien de perdu après une coupure |
| [Enclume](08-enclume) | Forge logicielle (petit GitLab) | Java 21, Spring Boot, JGit, PostgreSQL, Docker, SSE, React | Vrai serveur Git, relecture ligne à ligne, pipelines sur exécuteurs séparés, reprise après un arrêt brutal |
| [Loupe](09-loupe) | Recherche dans des documents (PDF, Word…) | Java 21, Helidon SE, PostgreSQL, PDFBox, React | Moteur de recherche maison, droits appliqués aux résultats, fichiers piégés isolés, index reconstruit s'il est perdu |
| [Folio](10-folio) | Comptabilité en partie double | Java 21, Micronaut, PostgreSQL, React | Écritures infalsifiables et numérotées sans trou, rapprochement bancaire, clôture, export légal FEC |
| [Quai](11-quai) | Itinéraires en transports en commun | Java 21, Vert.x, PostgreSQL, SSE, React | Calcul d'itinéraires maison sur les vrais horaires publics (GTFS), perturbations prises en compte en direct sur tous les serveurs |
| [Silo](12-silo) | Stockage d'objets compatible S3 | Java 21, Jetty, sans base de données, React | Deux disques peuvent mourir sans rien perdre (Reed-Solomon maison), réparation automatique, outils d'Amazon utilisables tels quels |
| [Sésame](13-sesame) | Connexion unique (OpenID Connect) | Java 21, Dropwizard, JDBI, PostgreSQL, React | Clés d'accès vérifiées sans bibliothèque, vol de jeton détecté, déconnexion annoncée à toutes les applications |
| [Pouls](14-pouls) | Mesures, tableaux et alertes | Java 21, Armeria, sans base de données, React | Base de mesures compressée et langage PromQL écrits ici, mêmes réponses que le vrai Prometheus, Grafana s'y branche tel quel |
| [Pli](15-pli) | Serveur de courrier et webmail | Java 21, Undertow, PostgreSQL, SSE, React | SMTP, IMAP et signatures écrits ici, comparés à Dovecot et dkimpy, aucun message accepté perdu, HTML piégé sans effet |
| [Roque](16-roque) | Club d'échecs en direct | Java 21, Jooby, WebSocket, PostgreSQL, React | Règles et moteur écrits ici, jugés par python-chess et Stockfish, pendule tenue par le serveur, aucun coup perdu après un arrêt brutal |

Chaque projet est autonome : son README explique comment le lancer, le tester, et pourquoi il est conçu ainsi.
Le plus rapide est Docker : dans le dossier du projet, copier `.env.example` en `.env`, le remplir, puis `docker compose up --build`.

La CI (`.github/workflows/ci.yml`) rejoue vérification des types, analyse statique, tests et scénarios navigateur.

## Licence

[MIT](LICENSE). Exceptions : la police Schibsted Grotesk de Guichet garde la sienne (SIL OFL 1.1), et la liste
d'ouvertures de Roque est dans le domaine public (CC0).
