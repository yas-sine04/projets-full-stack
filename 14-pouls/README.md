# Pouls : mesures, tableaux et alertes

Pouls relève les mesures de vos serveurs et de vos applications, les garde, les affiche, et prévient quand quelque chose
s'emballe. Il comprend les mêmes sources et le même langage (PromQL) que **Prometheus** : Grafana s'y branche sans
rien savoir de la différence.

Il n'y a **ni base de données, ni serveur annexe** : la compression des mesures, leur rangement sur disque, l'analyse et
le calcul des requêtes, le protocole de recopie de Prometheus et les graphiques sont écrits ici.

**Stack** : Java 21, Armeria, re2j, Jackson, React 19, TypeScript, SVG sans bibliothèque de graphiques.

## Lancer

```bash
cp .env.example .env   # puis choisir POULS_PASSWORD
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8091. Avec `DEMO_DATA=true`, une boutique imaginaire a déjà deux jours de passé.

Sans Docker (Java 21, Maven, Node 22). L'interface est compilée dans les ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
POULS_PASSWORD=demo-pouls-2026 DEMO_DATA=true java -jar target/pouls.jar
```

**À essayer** : sur le tableau « Boutique », choisir « 1 jour » et glisser la souris sur un pic d'erreurs pour l'agrandir ;
toutes les courbes montrent le même instant. Puis « Explorer », « En faire une alerte ».

## Brancher

| Quoi | Comment |
| --- | --- |
| Un programme qui publie `/metrics` | Page « Sources » |
| Une tâche courte | `curl --data-binary @- '…/api/v1/import?job=sauvegarde'` avec un jeton d'envoi |
| Un Prometheus existant | `remote_write` vers `/api/v1/write` avec un jeton d'envoi |
| Grafana | Source « Prometheus », en-tête `Authorization: Bearer JETON` avec un jeton de lecture |
| Slack, Mattermost, un programme à vous | Page « Alertes », « Qui prévenir » |

Avec un secret, chaque envoi porte `Pouls-Signature: sha256=…`, le HMAC-SHA256 du corps.

## Tester

```bash
cd server && mvn verify
```

```bash
cd web && npm test
```

```bash
cd e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web puis server
```

Le contrôle le plus parlant est `PrometheusTest` : **585 réponses enregistrées du vrai Prometheus 3.17**, sur les mêmes
mesures, doivent être retrouvées à l'identique, refus compris. `juge/enregistrer.py` refait l'enregistrement avec un
Prometheus de votre choix.

Mesuré sur une machine de développement partagée avec le client de l'essai, à prendre comme un ordre de grandeur :

| Essai | Résultat |
| --- | --- |
| Réception, 20 000 séries, format texte | environ 500 000 mesures par seconde |
| Deux `kill -9` pendant 4,8 millions de mesures | aucune mesure confirmée perdue, reparti en moins de 2 s |
| Courbe de 240 points sur 1 / 400 / 20 000 séries | 5 ms / 22 ms / 0,8 s |
| Place, une fois rangé (démonstration) | un peu plus de 2 octets par mesure |

## Conception

- **Compression** (`Chunk`) : on n'écrit que l'écart entre deux intervalles et les bits qui changent entre deux valeurs
  (méthode Gorilla). Un morceau ne chevauche jamais deux périodes : il va de la mémoire au disque sans être refait.
- **Rangement** (`Store`) : les dernières heures en mémoire et dans un journal ; puis des blocs de deux heures, fondus en
  blocs d'un jour, écrits à côté et renommés d'un coup. Un bloc illisible est mis de côté sans empêcher le démarrage.
- **Requêtes** (`Engine`) : tous les instants d'une courbe sont calculés en une passe. Une requête trop gourmande est
  arrêtée (30 s, 50 millions de mesures, 11 000 points) et le dit. Les expressions régulières passent par re2j, dont le
  temps reste proportionnel au texte : un motif piégé ne bloque pas le serveur.
- **Disparition** : une série qui n'est plus publiée est marquée comme finie. Sa courbe s'arrête, au lieu de traîner
  cinq minutes sur sa dernière valeur.
- **Alertes** (`Alerts`, `Sender`) : l'état et les envois en attente sont sur disque. Un redémarrage n'oublie rien et ne
  remet pas les durées à zéro. Un envoi raté est retenté onze fois, de plus en plus espacé.
- **Graphiques** : une couleur suit sa série, un trou reste un trou, et chaque graphique se lit aussi au clavier ou en
  tableau de valeurs.

## Limites connues

- Un seul serveur, sans copie : sauvegarder le dossier des données. Pour surveiller Pouls lui-même, il faut un autre outil.
- Le journal est écrit à chaque envoi mais forcé sur le disque chaque seconde : un programme tué ne perd rien, une
  **coupure de courant** peut perdre la dernière seconde.
- Pas de mesures en retard : une période se ferme une heure après sa fin. On ne peut donc pas importer un vieil historique.
- De PromQL manquent `@`, `count_values`, les histogrammes natifs et les règles d'enregistrement ; la requête est refusée
  clairement. `hour()` et ses semblables sur une valeur indéfinie rendent « indéfini », où Prometheus rend un nombre arbitraire.
- Un seul mot de passe pour la console, partagé par l'équipe, sans comptes ni rôles.
- Une alerte qui dure n'est pas rappelée, et une alerte en sourdine n'envoie rien. Pas d'envoi par e-mail.
- Pas de HTTPS intégré : le mettre derrière un proxy.
- Les sources et les destinataires peuvent être des adresses internes, c'est leur usage normal : ne donner le mot de passe
  qu'à des personnes de confiance.
- La CI n'a pas encore tourné sur GitHub.
