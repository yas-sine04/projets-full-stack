# Guichet

Support client pour plusieurs organisations. Leurs clients écrivent depuis un formulaire public et suivent l'échange par un lien secret, sans compte. L'équipe répond, note, attribue et priorise ; chaque demande porte une heure limite comptée sur les heures d'ouverture.

Java 21, Spring Boot 4, Spring Security, JDBC, Flyway, PostgreSQL 16. Pages rendues par Thymeleaf, rafraîchies par htmx. Aucune étape de construction côté navigateur.

## Lancer

Avec Docker :

```bash
cp .env.example .env
```

Choisir `POSTGRES_PASSWORD` dans `.env`, puis :

```bash
docker compose up --build
```

L'application répond sur <http://localhost:8083>. Avec `DEMO_DATA=true`, deux comptes existent, `admin@demo.test` et `agent@demo.test`, de mot de passe `demo-guichet-2026`.

Sans Docker, avec Java 21, Maven et PostgreSQL 16 :

```bash
createdb guichet
```

```bash
mvn package -Dmaven.test.skip=true
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/guichet DATABASE_USER=postgres DATABASE_PASSWORD=postgres DEMO_DATA=true java -jar target/guichet.jar
```

L'utilisateur PostgreSQL doit posséder la base. S'il n'est pas superutilisateur, il lui faut aussi le droit `CREATEROLE`, ou bien un administrateur prépare le rôle : `CREATE ROLE guichet_app NOLOGIN; GRANT guichet_app TO <utilisateur>;`.

| Variable | Défaut | Rôle |
|---|---|---|
| `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` | | Connexion PostgreSQL |
| `PORT` | `8083` | Port d'écoute |
| `DEMO_DATA` | `false` | Organisation d'exemple, à mot de passe public |
| `ATTEMPTS_PER_MINUTE` | `10` | Envois permis par adresse sans être connecté |
| `FORWARD_HEADERS` | `none` | `native` derrière un proxy inverse de confiance |

## Tester

Les tests créent et suppriment leurs propres bases sur un vrai PostgreSQL :

```bash
TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify
```

Puis les scénarios navigateur, qui lancent `target/guichet.jar` (la commande `psql` est nécessaire) :

```bash
cd e2e && npm ci && npx playwright install chromium && TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres npm test
```

- **Calendrier** : comparé à un décompte minute par minute sur 300 cas tirés au hasard, dans cinq fuseaux et autour des changements d'heure.
- **Isolation** : requêtes sans filtre, écritures chez un autre, 240 opérations simultanées de 12 organisations sur les mêmes connexions. Un test échoue si une table est ajoutée sans protection.
- **Navigateur** : messages croisés, brouillon conservé, recherche, invitations, et un parcours complet JavaScript désactivé.

## Conception

**L'isolation est dans la base.** Chaque transaction annonce son organisation (`Tenancy`), et des politiques *row-level security* ne montrent que ses lignes. Un `WHERE` oublié renvoie donc moins de données, jamais celles d'un autre. L'application travaille sous le rôle `guichet_app`, qui ne possède pas les tables et ne peut pas contourner les politiques. Les vérifications de clés étrangères ignorent ces politiques : les clés sont donc composées avec `org_id`.

**Quelques fonctions font exception, volontairement.** Avant de connaître l'organisation, il faut trouver un compte ou un lien : quatre fonctions `SECURITY DEFINER` répondent chacune à une question précise. Une cinquième sert la recherche. Derrière une politique, PostgreSQL n'utilise pas d'index pour l'opérateur plein texte ; la fonction filtre elle-même l'organisation et s'appuie sur un index `(org_id, search)`. Sur un million de messages, un mot rare se trouve en 2 ms au lieu de 410.

**Les délais sont des durées ouvrées.** `BusinessCalendar` compte les heures d'ouverture entre instants réels, donc juste aux changements d'heure. Le délai de résolution s'arrête quand on attend le demandeur ; le temps consommé est conservé à travers les pauses et les changements de priorité. L'échéance est enregistrée, ce qui permet de trier par urgence. Modifier les réglages ne change pas les échéances déjà fixées.

**Deux agents ne se marchent pas dessus.** Toute modification verrouille la demande. Une réponse rappelle le dernier message que l'agent avait sous les yeux : s'il en est arrivé un autre, elle n'est pas envoyée, l'échange est réaffiché et le texte conservé. Prendre une demande est exclusif, et le second agent apprend qui l'a prise.

**HTML d'abord.** Chaque action est un formulaire suivi d'une redirection. htmx ajoute le filtrage pendant la saisie et le rafraîchissement des échanges, en réutilisant les mêmes pages. Le champ de réponse est en dehors de la partie rafraîchie, pour ne jamais perdre un brouillon.

**Liens secrets.** Suivi et invitations reposent sur des jetons de 256 bits dont seule l'empreinte est enregistrée. Un agent peut remplacer un lien perdu ; l'ancien cesse aussitôt de fonctionner. La politique de contenu interdit tout script extérieur ou injecté.

## Limites connues

- Aucun e-mail n'est envoyé. Le demandeur doit garder son lien, et une invitation se transmet à la main. Il n'y a pas non plus de récupération de mot de passe.
- L'adresse du demandeur n'est pas vérifiée.
- L'application se connecte avec l'utilisateur propriétaire puis change de rôle. Cela protège des oublis, pas d'une injection SQL qui rétablirait le rôle d'origine ; toutes les requêtes sont paramétrées. Pour une séparation stricte, donner à l'application un utilisateur distinct de celui des migrations.
- La limite d'envois est comptée par serveur, en mémoire.
- La recherche exige que tous les mots figurent dans un même message, ou dans le sujet et l'identité du demandeur.
- Pas de pièces jointes.
