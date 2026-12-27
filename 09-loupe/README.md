# Loupe : chercher dans tous ses documents

On dépose des PDF, des documents Word, des pages web ; on retrouve ensuite une phrase, avec le passage surligné et le
numéro de la page. Les documents sont rangés en collections, que l'on partage en lecture ou en modification.

Le moteur de recherche (index, classement, analyse du français) est écrit ici, **sans Lucene ni Elasticsearch**.

**Stack** : Java 21, Helidon SE 4, PostgreSQL, Flyway, PDFBox, jsoup, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
docker compose up --build
```

Ouvrir http://localhost:8086. Avec `DEMO_DATA=true` : `demo@demo.test` et `alex@demo.test`, mot de passe
`demo-loupe-2026`. À essayer : `loyers`, `"dépôt de garantie"`, `chaudière -bail`, `titre:avenant`, ou `assurence`
pour la correction.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `loupe`). L'interface est compilée dans les ressources
du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/loupe DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
DEMO_DATA=true java -jar target/loupe.jar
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

- **Le moteur contre un modèle naïf** : 40 histoires tirées au hasard (ajouts, modifications, suppressions, fusions,
  réouvertures) ; après chacune, les résultats doivent égaler ceux d'une simple lecture de tous les textes.
- **Index abîmé** : 300 copies altérées au hasard doivent toutes être refusées, jamais lues de travers.
- **Fichiers piégés** : archive de 150 Ko qui en déplie 150 millions, entité XML vers un fichier local, PDF verrouillé
  ou coupé. Chacun est expliqué à la personne, et le document suivant est lu normalement.
- **Droits** : une collection invisible n'apparaît ni dans les résultats, ni dans les comptes, ni dans les corrections.
- **Pannes** : arrêt en pleine lecture, index effacé, abîmé ou remplacé par une vieille copie, base restaurée.

## Conception

**Moteur** (`index/`, ne dépend que de Java, règle vérifiée par un test d'architecture).

- L'index est fait de fichiers jamais modifiés, lus directement depuis le disque. Un lot de documents crée un fichier ;
  les petits sont fusionnés au fur et à mesure. Une liste des fichiers en service, remplacée d'un seul geste, fait foi :
  une recherche voit toujours un état complet, sans verrou.
- Le classement suit BM25, une formule qui favorise les mots rares et les textes courts. Le titre compte davantage.
- L'analyse du français retire accents, élisions et mots vides, et rapproche pluriels et féminins avec prudence : mieux
  vaut manquer un rapprochement que confondre deux mots. Chaque fichier porte une somme de contrôle.

**La base fait foi, l'index se reconstruit.** Un déclencheur PostgreSQL note chaque document à réindexer dans la même
transaction que sa modification, même lors d'une suppression en cascade. La note n'est retirée qu'une fois l'index écrit
sur le disque : après un arrêt, au pire, le même travail est refait. La base retient aussi quel index elle connaît ;
s'il manque, est abîmé ou ne correspond pas, tout est réindexé au démarrage.

**Droits.** Les collections visibles sont lues dans la base à chaque recherche : un accès retiré l'est tout de suite.
Les résultats sont relus dans la base avant d'être montrés, car l'index peut avoir un instant de retard.

**Lecture des fichiers.** Un document reçu est un danger possible. Chacun est lu par un programme séparé, limité à
512 Mo et 60 secondes, qui ne reçoit pas le mot de passe de la base dans son environnement. Le format est reconnu au
contenu, pas au nom. Après trois essais, un fichier est mis de côté avec une explication et un bouton « Relire ».

**Affichage.** Le texte d'un document n'est jamais traité comme du HTML. Seul un PDF s'ouvre dans le navigateur ; les
autres fichiers sont toujours téléchargés.

**Mesures** (4 cœurs, 300 mots par document) : 20 000 documents réindexés en 15 s, puis 20 ms au plus par recherche
par l'API (médiane). Le moteur seul, avec 100 000 documents : 110 Mo sur le disque, 26 ms au plus par recherche.

## Limites connues

- Pas de reconnaissance de texte : un PDF numérisé en images ne se trouve que par son titre, et la page le signale.
- Un seul serveur à la fois : l'index est sur son disque.
- Le programme de lecture tourne avec le même utilisateur que le serveur. Il résiste aux pannes et aux excès, pas à une
  faille qui permettrait d'exécuter du code ; il faudrait alors un conteneur par lecture.
- Au-delà de deux millions de caractères, seul le début d'un document est lu. L'analyse est faite pour le français.
- Pas de quota par personne, d'invitation par e-mail ni de réinitialisation du mot de passe.
- À sauvegarder : la base et le dossier `fichiers`. L'index n'en a pas besoin ; après avoir restauré la base, effacer le
  dossier `index` garantit une reconstruction complète.
