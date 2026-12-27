# Comptoir : boutique en ligne

Catalogue, panier, commande, paiement par notification signée et gestion du stock, pour une petite papeterie.
Le cœur du projet : **ne jamais vendre un article qu'on n'a pas, ne jamais commander ni encaisser deux fois**,
même quand les demandes sont simultanées, répétées ou arrivent dans le désordre.

**Stack** : Java 21, Spring Boot 4 (Web MVC, Security, Data JPA, Session JDBC), PostgreSQL, Flyway, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis remplir les valeurs
docker compose up --build
```

Ouvrir http://localhost:8081. Avec `DEMO_DATA=true`, la base contient huit articles et un compte
`client@demo.test`, mot de passe `demo-comptoir-2026`. L'administrateur est celui de `.env`.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL) :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/comptoir DATABASE_USER=postgres DATABASE_PASSWORD=postgres \
WEBHOOK_SECRET=secret-de-developpement WEB_LOCATION=file:../web/dist/ \
PAYMENT_SIMULATOR=true DEMO_DATA=true java -jar target/comptoir.jar
```

Sans `ADMIN_EMAIL`, les données de démonstration créent aussi `admin@demo.test`, même mot de passe.

## Tester

```bash
cd server && TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify
```

```bash
cd web && npm test
```

```bash
cd e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web et server ; demande psql
```

Les tests Java passent par de vraies requêtes HTTP et un vrai PostgreSQL, dans une base créée puis supprimée.
Beaucoup lancent les demandes au même instant : 30 acheteurs pour 5 exemplaires, 10 doubles clics, un paiement
contre l'expiration de la commande, quatre instances qui expirent le même lot, des paniers croisés.

## Conception

**Cycle de vie d'une commande**

```
PENDING ──paiement──▶ PAID ──▶ SHIPPED
   ├──client──▶ CANCELLED   (stock rendu)
   └──délai───▶ EXPIRED     (stock rendu)
```

**Stock.** `product.stock` est la quantité encore vendable. Commander la diminue par une seule instruction,
`UPDATE … SET stock = stock - n WHERE stock >= n` : aucune lecture préalable ne peut être périmée. Une contrainte
`CHECK (stock >= 0)` sert de dernier filet. Hibernate n'écrit jamais cette colonne (`updatable = false`), sinon
modifier une description écraserait les ventes survenues depuis l'ouverture de la fiche.

**Interblocages.** Les verrous sont toujours pris dans le même ordre : compte ou commande, puis articles par
identifiant croissant. Un test mélange paniers inversés, annulations et expirations.

**Commande unique.** Le navigateur envoie une `Idempotency-Key` liée au contenu du panier. Si la réponse se perd,
réessayer retrouve la commande déjà passée. Même clé avec un autre contenu : refus.

**Prix.** Le client envoie le total qu'il a vu. S'il ne correspond plus, la commande est refusée et le panier
affiche le nouveau prix. Les lignes de commande copient nom et prix. Tous les montants sont en centimes entiers.

**Paiement.** Seule la notification du prestataire valide une commande, jamais le navigateur. Elle est signée
(HMAC-SHA256 de l'horodatage et du corps brut), refusée au-delà de 5 minutes, et traitée une seule fois. Un paiement
qui arrive après l'expiration, ou d'un mauvais montant, est marqué `REFUND_DUE` plutôt que perdu en silence.

**Expiration.** Une tâche périodique utilise `FOR UPDATE SKIP LOCKED` : plusieurs instances peuvent tourner sans
traiter deux fois la même commande.

**Sécurité.** Sessions en base avec cookie `HttpOnly` et `SameSite=Lax`, renouvelées à la connexion. Jeton CSRF.
BCrypt au coût 12, avec un temps de réponse identique si le compte n'existe pas. Champs JSON inconnus refusés.
La commande d'un autre client répond 404. Politique CSP stricte. Tentatives de connexion limitées.

## Limites connues

- Le prestataire de paiement est simulé. Le simulateur produit une vraie notification signée et n'existe pas si
  `PAYMENT_SIMULATOR=false` ; il reste alors à brancher la page de paiement d'un vrai prestataire.
- Le remboursement est signalé (`REFUND_DUE` et journal) mais pas exécuté.
- Pas de TVA, de frais de port, d'adresse de livraison ni d'e-mails, dont celui de vérification d'adresse.
- La limite de tentatives est comptée par instance, en mémoire.
- La recherche parcourt la table : suffisant pour quelques milliers d'articles.
