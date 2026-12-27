# Quai : itinéraires en transports en commun

On indique un départ et une arrivée ; Quai propose les meilleurs trajets, en tenant compte des retards, des courses
supprimées et des arrêts fermés que les agents signalent. Une page déjà ouverte se met à jour toute seule.

Il lit le format GTFS, celui dans lequel les réseaux publient leurs horaires : on peut y mettre sa propre ville.
Le calcul d'itinéraires, la lecture du GTFS et le plan du réseau sont écrits ici, **sans bibliothèque ni service de
cartes extérieur**.

**Stack** : Java 21, Vert.x 5, PostgreSQL, Flyway, Server-Sent Events, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8088. Avec `DEMO_DATA=true`, on voyage dans Port-Lumen, une ville imaginaire. L'espace des
agents s'ouvre avec `demo@demo.test`, mot de passe `demo-quai-2026`.

À essayer : chercher Plage → Plateau, garder la page ouverte, puis supprimer la course proposée depuis une autre
fenêtre, dans « Agents ».

**Avec un vrai réseau** : dans « Agents », « Horaires », importer un fichier GTFS, par exemple celui
[de Rennes](https://eu.ftp.opendatasoft.com/star/gtfs/GTFS_STAR_BUS_METRO_EN_COURS.zip) ou un autre trouvé sur
[transport.data.gouv.fr](https://transport.data.gouv.fr), puis le mettre en service.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `quai`). L'interface est compilée dans les ressources
du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/quai DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
DEMO_DATA=true java -jar target/quai.jar
```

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

Les contrôles les plus parlants :

- **L'algorithme contre un calcul naïf** : sur 700 réseaux tirés au hasard, avec retards, suppressions, fermetures,
  courses après minuit et changements d'heure, les deux doivent trouver exactement les mêmes compromis. Chaque trajet
  annoncé est aussi refait pas à pas pour vérifier qu'il est possible.
- **Fichiers défectueux** : 4 000 archives abîmées sont lues ou refusées avec une explication, jamais une panne.
- **Deux serveurs** : une perturbation signalée sur l'un change les réponses de l'autre, même après une coupure de sa
  connexion à la base.
- **Changer d'horaires en plein trafic** : aucune recherche ne doit échouer pendant le remplacement.

## Conception

**Le calcul** (`plan/`, ne dépend que de Java, règle vérifiée par un test d'architecture).

- C'est l'algorithme RAPTOR : au premier tour, où peut-on aller avec un véhicule ; au deuxième, avec deux ; et ainsi
  de suite. Les départs sont essayés du plus tardif au plus proche, ce qui donne d'un coup tous les bons compromis
  entre partir tard, arriver tôt et changer peu.
- « Arriver avant » utilise le même code sur un réseau où le temps est inversé.
- Pour chaque jour demandé, les courses qui roulent sont rassemblées une fois, perturbations comprises. La recherche
  n'a donc aucun cas particulier à traiter. Un retard qui fait doubler un bus par le suivant est géré à ce moment-là.
- Un changement de plus doit faire gagner au moins trois minutes, sinon le trajet n'est pas montré.

**Les heures.** GTFS compte depuis « midi moins douze heures », et une course de 1 h du matin s'y écrit 25:00 la
veille. Suivre cette règle à la lettre rend justes les nuits et les changements d'heure.

**En direct.** Chaque serveur garde le réseau en mémoire, dans un état figé, remplacé d'un seul geste. Une recherche
voit donc toujours un réseau cohérent. PostgreSQL prévient les serveurs (`LISTEN`/`NOTIFY`), qui préviennent les
navigateurs ; après une coupure, chacun relit tout plutôt que de supposer.

**Les perturbations gardent les identifiants du fichier**, et non une clé vers les horaires : elles survivent à un
nouvel import. Si une course n'y existe plus, l'agent voit que son signalement est sans effet.

**De vrais fichiers, donc imparfaits.** Une ligne fautive est écartée et signalée, le reste sert quand même. Les
quais de même nom au même endroit deviennent un seul arrêt. Une couleur de texte illisible sur celle de la ligne est
remplacée.

**Mesures** (4 cœurs, réseau de Rennes de décembre 2026 : 87 713 courses, près de 2 millions de passages) : import en
2 s, 41 Mo en mémoire pour les horaires, 3 ms par recherche (médiane) et 64 ms pour 99 % d'entre elles.
Avec 16 voyageurs qui cherchent sans arrêt : 29 ms, et 122 ms pour 99 % des réponses.

## Limites connues

- Les perturbations sont saisies par les agents ; les flux temps réel (GTFS-RT) ne sont pas lus.
- La marche est estimée à vol d'oiseau plus 30 % : Quai ne connaît ni les rues ni les rivières. On part d'un arrêt ou
  d'un point du plan, pas d'une adresse.
- Dans un même arrêt, le premier quai est supposé à portée immédiate. Au plus six véhicules par trajet.
- Pensé pour une agglomération. Le navigateur reçoit la liste de tous les arrêts, ce qui serait lourd pour un pays
  entier.
- L'accessibilité en fauteuil dépend de ce que le fichier déclare : une information absente compte comme « non ».
- Tous les agents ont les mêmes droits. Pas de réinitialisation du mot de passe par e-mail.
