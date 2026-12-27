# Enclume : une petite forge logicielle

On y envoie son code avec `git push`, on ouvre des tickets, on relit ligne par ligne, on fusionne, et chaque envoi lance
des travaux automatiques dont le journal défile en direct. Le tout sur son propre serveur, façon petit GitLab.

Deux programmes : le **serveur** (site, API et Git) et l'**exécuteur**, qui lance les travaux dans des conteneurs et peut
tourner sur d'autres machines.

**Stack** : Java 21, Spring Boot 4, JGit, PostgreSQL, Flyway, Docker, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD et RUNNER_TOKEN
docker compose up --build
```

Ouvrir http://localhost:8085. Avec `DEMO_DATA=true` : comptes `demo` et `alex`, mot de passe `demo-enclume-2026`, et un
dépôt d'exemple avec une demande de fusion à relire. Pour envoyer du code, créer un jeton dans « Mon compte » et le
donner à Git comme mot de passe.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `enclume`). L'interface est compilée dans les ressources
du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd .. && mvn package -DskipTests
```

```bash
LC_ALL=C.UTF-8 DATABASE_URL=jdbc:postgresql://localhost:5432/enclume DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
RUNNER_TOKEN=un-jeton-de-20-caracteres DEMO_DATA=true java -jar server/target/enclume-server.jar
```

```bash
LC_ALL=C.UTF-8 SERVER_URL=http://localhost:8085 RUNNER_TOKEN=un-jeton-de-20-caracteres java -jar runner/target/enclume-runner.jar
```

L'exécuteur demande Docker. `EXECUTOR=shell` s'en passe, mais lance les travaux **sans aucune isolation** : à réserver à
son propre code.

## Décrire un pipeline

Un fichier `.enclume.yml` à la racine du dépôt :

```yaml
image: node:22-alpine
jobs:
  tests:
    script:
      - npm ci
      - npm test
  paquet:
    needs: tests
    timeout: 10        # minutes
    script: npm run build
```

Chaque travail part d'une copie neuve du code ; ceux qui ne s'attendent pas tournent en même temps.

## Tester

```bash
TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify   # demande git
```

```bash
cd web && npm test
```

```bash
cd e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web puis Maven ; demande psql, git et python3
```

Les tests du serveur utilisent un vrai PostgreSQL et la vraie commande `git`. Les plus parlants :

- **Arrêt brutal** entre le déplacement de la branche et la mise à jour de la base : au redémarrage la demande passe bien
  à « fusionnée » et le ticket cité se ferme, une seule fois.
- **Huit fusions simultanées** sur la même branche : aucune modification perdue, aucune fusion en double.
- **Exécuteur disparu** : son travail est repris par un autre, et ce qu'il envoie ensuite est refusé.
- **Journal** : réponses perdues et envois répétés ne créent ni trou ni doublon.
- **Navigateur** : un changement suivi du ticket à la fusion, à deux, avec de vrais `git push` et de vrais travaux.

## Conception

**Git fait foi.** Les branches vivent dans les dépôts sur disque ; la base ne garde que la dernière position traitée. Après
chaque envoi, au démarrage et toutes les dix minutes, une même fonction compare les deux et en tire les conséquences
(commits ajoutés aux demandes, fusions, pipelines). La rejouer ne change rien, donc un arrêt au milieu se rattrape seul.

**Fusionner.** La fusion est calculée en mémoire, notée en base, puis la branche n'avance que si elle n'a pas bougé
entre-temps ; sinon on recalcule. La personne fusionne le commit qu'elle a vu : si un autre est arrivé, elle est prévenue.
Une approbation ne vaut que pour le commit relu. Une fusion faite à la main puis envoyée est reconnue.

**Relire.** Un commentaire est attaché à une ligne d'une version précise. Quand le code change, sa position est retrouvée
en suivant les différences ; si la ligne a été réécrite, la discussion reste, avec son extrait d'origine.

**Travaux.** La file est dans PostgreSQL (`FOR UPDATE SKIP LOCKED`). Un exécuteur prend un travail pour 45 secondes,
renouvelées tant qu'il donne des nouvelles, avec un jeton propre à cette prise. Après deux abandons, le travail échoue au
lieu de tourner sans fin. Un exécuteur qu'on arrête proprement rend ses travaux aussitôt.

**Temps réel.** Le serveur annonce seulement *ce qui* a changé (`ticket:12`, `job:7`), et chaque page relit ce qu'elle
affiche. Les droits sont donc vérifiés à chaque lecture, et une annonce perdue n'a pas d'effet durable.

**Sécurité.**

- Un dépôt privé répond « introuvable » aux autres, par le site, l'API et Git.
- Jetons d'accès, d'exécuteur et de session gardés sous forme d'empreinte ; jetons en lecture seule possibles.
- Le HTML écrit dans un texte ou un fichier est affiché, jamais interprété ; les fichiers bruts sont servis inertes.
- Conteneurs des travaux : mémoire, processeur et nombre de processus limités, droits système réduits, aucun accès au
  Docker de la machine ni aux jetons.
- L'historique créé depuis le site ne contient pas l'adresse e-mail des comptes.

## Limites connues

- L'exécuteur accède au Docker de sa machine, ce qui équivaut à en être administrateur. Les travaux n'y ont pas accès,
  mais un conteneur n'est pas une machine virtuelle : pour du code inconnu, installer l'exécuteur sur une machine à part.
- **L'inscription est ouverte** à qui atteint le site, et l'exécuteur commun sert à tous les comptes. Ne pas exposer tel
  quel sur Internet.
- Un seul serveur à la fois : les dépôts sont sur son disque et les annonces en direct passent par sa mémoire.
- Pas de SSH, de Git LFS, de variables secrètes, de cache ni de fichiers conservés entre les travaux.
- Pas de duplication de dépôt : on ne propose un changement que si l'on a le droit d'écriture.
- L'application n'envoie pas d'e-mails : ni mot de passe oublié, ni vérification d'adresse.
