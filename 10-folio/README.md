# Folio : comptabilité en partie double

On saisit ses dépenses et ses recettes, on importe le relevé de la banque, on rapproche, on clôture l'année.
Une écriture validée ne change plus jamais : on ne la corrige que par une écriture inverse, comme la loi le demande.

**Stack** : Java 21, Micronaut 4, PostgreSQL, Flyway, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8087. Avec `DEMO_DATA=true` : `demo@demo.test` (propriétaire) et `alex@demo.test` (lecture),
mot de passe `demo-folio-2026`. L'atelier d'exemple a une année close et une année en cours. À essayer : valider les
brouillons, puis terminer le rapprochement dans « Banque ».

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `folio`). L'interface est compilée dans les ressources
du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/folio DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
DEMO_DATA=true java -jar target/folio.jar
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

- **Tricher en SQL** : modifier, supprimer ou ajouter une ligne à une écriture validée, sauter un numéro, écrire dans
  un exercice clos. La base refuse. Si l'on désactive ses règles pour y parvenir, le contrôle des empreintes désigne
  l'écriture touchée.
- **Validations simultanées** : les numéros restent sans trou ni doublon.
- **Clôtures tirées au hasard** : le bilan d'ouverture doit égaler le bilan de clôture.
- **Rapprochement** : la recherche de groupes est comparée à l'essai de toutes les combinaisons.
- **Relevés abîmés** : 6 000 fichiers altérés ; aucun ne doit provoquer de panne.

## Conception

**Des centimes entiers partout**, jamais de nombre à virgule. La TVA est la différence entre le total et le hors taxe :
une écriture guidée est toujours équilibrée.

**Les règles sont dans PostgreSQL**, par des déclencheurs : écriture équilibrée, date dans l'exercice, numéro suivant,
rien ne change après validation. Aucun code, présent ou futur, ne peut les contourner par mégarde.

**Numéros sans trou.** Une séquence PostgreSQL en laisse après une annulation. Ici, la ligne de l'exercice porte le
dernier numéro et sert de verrou : les validations d'un même exercice passent l'une après l'autre.

**Empreintes en chaîne.** Chaque écriture validée porte un SHA-256 qui dépend de la précédente. Quelqu'un qui a tous
les droits sur la base pourrait recalculer la chaîne entière : c'est pourquoi l'interface invite à noter la dernière
empreinte ailleurs.

**Rapprochement bancaire.** Une opération est dite certaine quand une seule écriture, ou un seul groupe, peut lui
correspondre dans les deux sens. Dans le doute, Folio propose et la personne décide. L'écran part du solde comptable et
explique chaque écart jusqu'au solde annoncé par la banque. Réimporter un relevé n'ajoute rien en double.

**Clôture.** Les soldes du bilan passent à l'exercice suivant. Les factures non lettrées y sont reportées une par une,
pour pouvoir les lettrer quand leur règlement arrive.

**Domaine isolé.** `books/` et `bank/` ne dépendent que de Java ; un test d'architecture le vérifie.

**Mesures** (4 cœurs, 30 000 écritures de 3 lignes dans un exercice) : 5 000 écritures validées en 1,5 s, contrôle de
toutes les empreintes en 0,5 s, recherche en 0,15 s, bilan en 0,03 s, 20 000 opérations bancaires importées en 0,4 s.
Trois arrêts brutaux en pleine validation : aucun lot à moitié validé.

## Limites connues

- Folio n'est ni certifié ni relu par un expert-comptable. Le format du FEC suit l'arrêté (18 colonnes), mais n'a pas
  été passé dans l'outil « Test Compta Demat » de l'administration : à faire avant de s'en servir pour de vrai.
- Pas de déclaration de TVA, de paie, de calcul d'amortissement, ni de pièce jointe aux écritures.
- Euros seulement. Le plan de comptes suit les classes 1 à 7 du plan comptable général.
- Les relevés s'importent par fichier ; il n'y a pas de connexion directe à la banque.
- Le bouton des opérations certaines traite les 1 000 plus anciennes à la fois.
- Pas d'invitation par e-mail ni de réinitialisation du mot de passe.
