# Carreau : un tableur à plusieurs

On ouvre la même feuille à plusieurs, on écrit des formules en français (`=SOMME(B2:B9)`, `=SI(C2>B2;"Dépassé";"OK")`),
et chacun voit en direct les valeurs se recalculer, qui est là et où.

Le moteur de formules et la synchronisation sont écrits ici, **sans bibliothèque de tableur ni d'édition collaborative**.

**Stack** : Java 21, Javalin 7 (REST et WebSocket), PostgreSQL, Flyway, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
docker compose up --build
```

Ouvrir http://localhost:8084. Avec `DEMO_DATA=true` : `demo@demo.test` et `alex@demo.test`, mot de passe
`demo-carreau-2026`. Pour voir la collaboration, ouvrir le second compte dans une fenêtre privée.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `carreau`). L'interface est compilée dans les
ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/carreau DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
DEMO_DATA=true java -jar target/carreau.jar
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

- **Recalcul partiel = recalcul complet** : 400 feuilles tirées au hasard subissent chacune 25 modifications ; après
  chacune, le résultat doit égaler celui d'une feuille neuve calculée en entier.
- **Convergence** : six personnes modifient et déplacent des lignes en même temps par de vraies connexions ; toutes
  doivent finir avec la même feuille, celle qui est en base.
- **Navigateur** : une personne tape pendant qu'une autre insère des lignes au-dessus ; une coupure de réseau au milieu
  d'une saisie ; un collage venu d'un autre tableur ; tout au clavier.

## Conception

**Moteur** (`engine/`, aucune dépendance, règle vérifiée par un test d'architecture).

- Une formule devient un arbre ; chaque cellule connaît celles dont elle dépend. Une modification ne recalcule que ce
  qui en découle, dans le bon ordre. Les cycles sont trouvés par l'algorithme de Tarjan, écrit sans récursion : une
  chaîne de 2 000 cellules ne fait pas déborder la pile.
- Calcul décimal : `0,1 + 0,2` donne `0,3`.
- Le coût d'une feuille est borné avant de calculer. Une formule trop lourde est refusée au lieu de bloquer le serveur.

**Modifications simultanées.** Le serveur est l'arbitre : il applique les modifications d'un classeur une par une et
leur donne un numéro. Le navigateur envoie la sienne avec le numéro de la version qu'il voyait ; si des lignes ont été
insérées depuis, le serveur déplace les cellules visées et réécrit les références de la formule avant de l'appliquer.
Deux saisies dans la même cellule : la dernière reçue gagne.

**Coupures.** Chaque modification porte un identifiant choisi par le navigateur. Après une reconnexion, il renvoie tout
ce qui n'a pas été confirmé, et le serveur ignore ce qu'il a déjà appliqué : rien n'est perdu ni appliqué deux fois,
tant que l'onglet reste ouvert.

**Annuler** ne défait que ses propres modifications, et laisse une cellule que quelqu'un d'autre a changée depuis.
Annuler une suppression de lignes rend aussi leur forme aux formules devenues `#REF!`.

**Interface.** Seules les cellules visibles existent dans la page, sur 104 000. La saisie s'affiche aussitôt, en
italique, jusqu'à la réponse du serveur. La feuille s'utilise entièrement au clavier ; Échap puis Tab permet d'en sortir.

**Sécurité.** Mots de passe dérivés par PBKDF2, session en cookie `HttpOnly`, origine vérifiée sur les écritures et à
l'ouverture du WebSocket, liens de partage gardés en base sous forme d'empreinte, retrait d'accès immédiat, même sur une
connexion ouverte. L'export CSV neutralise les textes qu'un autre tableur prendrait pour des formules.

## Limites connues

- Un seul serveur à la fois. Un second ne corromprait rien (la version est vérifiée en base), mais les participants
  répartis sur deux serveurs ne se verraient pas en direct.
- Une feuille par classeur, 2 000 lignes sur 52 colonnes (A à AZ). Ni mise en forme, ni dates, ni largeurs réglables.
- Feuille entièrement remplie de formules (102 000), mesurée sur une machine de développement : changer la cellule dont
  tout dépend prend moins d'une seconde, mais insérer une ligne ou tout coller environ 8 secondes.
- Annuler et rétablir s'oublient quand on ferme l'onglet, ou quand quelqu'un d'autre insère ou supprime des lignes.
- Ni mot de passe oublié, ni vérification d'adresse e-mail : l'application n'envoie pas d'e-mails.
