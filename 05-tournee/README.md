# Tournée : planifier des livraisons

On indique des livraisons avec leurs horaires, des véhicules avec leur capacité ; Tournée décide qui livre quoi et
dans quel ordre. Le calcul s'affiche en direct sur la carte et peut être arrêté à tout moment.

C'est le problème de tournées de véhicules avec capacités et fenêtres horaires (VRPTW), NP-difficile. Le solveur est
écrit ici, **sans bibliothèque d'optimisation**.

**Stack** : Java 21, Quarkus 4 (REST, SSE, Scheduler), PostgreSQL, Flyway, React 19, TypeScript, SVG.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
docker compose up --build
```

Ouvrir http://localhost:8082. Avec `DEMO_DATA=true` : `demo@demo.test`, mot de passe `demo-tournee-2026`.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `tournee`). L'interface est compilée dans les
ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/tournee DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
DEMO_DATA=true java -jar target/quarkus-app/quarkus-run.jar
```

Import CSV : colonnes `nom;latitude;longitude`, puis au choix `quantité;durée;ouverture;fermeture`.

## Tester

```bash
cd server && TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify
```

```bash
cd web && npm test
```

```bash
cd e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web puis server ; demande psql
```

Comment savoir qu'un solveur a raison ? Trois contrôles :

1. **Optimum connu** : sur 12 petits cas (7 livraisons, 2 véhicules), le résultat doit égaler celui d'une recherche
   exhaustive, volontairement naïve.
2. **Contrôleur indépendant** : `SolutionChecker` recalcule heures, charges et distances depuis les données de départ.
   Il vérifie chaque solution intermédiaire des tests, et aussi en production avant tout enregistrement.
3. **Progrès** : chaque solution annoncée est strictement meilleure que la précédente.

## Conception

**Solveur** (`solver/`, sans aucune dépendance au reste). Recherche à grand voisinage :

- une première solution est construite en plaçant d'abord les livraisons qui ont le moins d'alternatives (regret) ;
- à chaque itération, on retire quelques livraisons (au hasard, les plus coûteuses, des voisines, ou une tournée
  entière) et on les réinsère au mieux ;
- un résultat un peu moins bon est parfois accepté, de moins en moins (recuit simulé), pour sortir des impasses.

Priorité : livrer le plus de clients, puis rouler le moins possible. Chaque tournée garde, par étape, l'heure au plus
tôt et au plus tard : savoir si une insertion est possible se fait en temps constant. Avec un nombre d'itérations fixé,
même graine et mêmes données donnent le même résultat.

**Calculs en arrière-plan.** Ils ont leurs propres threads, en nombre limité et de basse priorité, pour que le site
continue de répondre. File d'attente bornée, deux calculs par compte. À l'arrêt du serveur, chacun enregistre son
meilleur résultat.

**Direct.** Un flux SSE envoie l'état actuel dès la connexion, puis au plus cinq mises à jour par seconde. Recharger la
page retrouve donc le calcul en cours.

**Cohérence.** Chaque journée a un numéro de version. Un résultat n'est enregistré que si les données n'ont pas changé
pendant le calcul, et modifier une donnée utile efface les tournées devenues fausses (renommer les garde). Deux onglets
ne peuvent pas s'écraser.

**Livraisons impossibles.** L'application dit pourquoi : trop volumineuse, impossible d'y être à l'heure, ou plus de
place. Pour ce dernier motif, rien ne prouve qu'aucune solution n'existe : la recherche n'en a pas trouvé.

**Une journée est un document JSONB** : toujours lue et écrite en entier, validée à l'entrée.

**Sécurité.** Jetons de session hachés en base, cookie `HttpOnly`/`SameSite=Lax`, contrôle de l'origine des écritures,
PBKDF2 à 600 000 itérations, politique CSP stricte, journée d'autrui « introuvable », formules neutralisées dans l'export.

## Limites connues

- Les distances sont estimées : vol d'oiseau multiplié par 1,3, à vitesse constante. Ni réseau routier ni trafic. Il
  suffirait de remplacer `Problem.meters` et `travelSeconds` par la matrice d'un service d'itinéraires.
- La carte n'a pas de fond : cela supposerait un fournisseur de tuiles externe.
- Les calculs en cours vivent en mémoire : une seule instance du serveur. Un arrêt brutal perd le calcul, pas les données.
- 300 livraisons et 8 véhicules par journée ; pas de pause des conducteurs ni de tournée passant minuit.
- Pas de vérification d'adresse e-mail.
