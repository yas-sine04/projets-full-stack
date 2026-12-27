# Sésame : une seule connexion pour toutes les applications

Sésame est le « Se connecter avec… » d'une entreprise ou d'une association. Les applications lui confient la connexion
par le protocole standard OpenID Connect. Chacun y gère ses clés d'accès, ses sessions et ce que les applications voient
de lui ; l'administration y gère les personnes, les groupes et les applications.

Le protocole, la signature des jetons, la vérification des clés d'accès (WebAuthn) et les codes à six chiffres sont
écrits ici, avec la cryptographie du JDK. Seul Argon2, absent du JDK, vient de Bouncy Castle.

**Stack** : Java 21, Dropwizard 5, JDBI, PostgreSQL, Flyway, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD et SESAME_KEY (openssl rand -base64 32)
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8090. Avec `DEMO_DATA=true`, se connecter avec `demo@demo.test` (administration) ou
`alix@demo.test`, mot de passe `demo-sesame-2026`.

**À essayer** : deux petites applications d'exemple, qui utilisent une bibliothèque OpenID Connect du commerce.

```bash
cd exemple && npm ci && npm start
```

Entrer sur http://localhost:9000, puis sur http://localhost:9000/notes : la seconde est réservée au groupe Comptabilité
et exige la double vérification. Se déconnecter de Sésame dans un autre onglet : le journal l'apprend aussitôt. (Avec
Docker, Sésame ne peut pas joindre le `localhost` de votre machine : cette annonce ne marche qu'en lançant sans Docker.)

Sans Docker (Java 21, Maven, Node 22, PostgreSQL avec une base `sesame`). L'interface est compilée dans les ressources
du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
SESAME_KEY=$(openssl rand -base64 32) DATABASE_URL=jdbc:postgresql://localhost:5432/sesame DATABASE_USER=postgres \
DATABASE_PASSWORD=postgres DEMO_DATA=true java -jar target/sesame.jar
```

`SESAME_KEY` doit rester la même d'un lancement à l'autre.

## Tester

```bash
cd server && TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify
```

```bash
cd web && npm test
```

```bash
cd exemple && npm ci && cd ../e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web puis server ; demande psql
```

Les contrôles les plus parlants :

- **Jugé par d'autres** : les jetons sont vérifiés par la bibliothèque Java de Nimbus, et les scénarios navigateur passent
  par `openid-client`. Ni l'une ni l'autre ne partage de code avec Sésame.
- **Copies et rejeux** : vingt échanges simultanés du même code, un seul réussit ; un jeton réutilisé coupe tout l'accès.
- **Clés d'accès** : chaque octet signé est modifié tour à tour, et 20 000 réponses abîmées au hasard sont refusées
  proprement. Dans le navigateur, Chromium fournit un lecteur d'empreintes virtuel.
- **Rien à voler dans la base** : après un parcours complet, aucun mot de passe, code ou jeton n'y est lisible.
- **Deux cents jours en accéléré** : les clés de signature changent sans qu'une application rencontre une clé inconnue.

Mesuré à la main, sur une machine de développement, avec deux serveurs sur la même base : 285 entrées complètes par
seconde (accord puis jeton), 44 connexions par mot de passe par seconde (Argon2 est lent exprès). Un `kill -9` d'un
serveur pendant 4 500 renouvellements de jetons n'a fait perdre aucun accès.

## Conception

**Une décision, une fonction.** Ce qui manque avant de laisser entrer quelqu'un (connexion, droit, double vérification,
accord) est décidé par `Decision`, sans base ni réseau. La réponse directe et la page de connexion passent par elle :
impossible d'oublier une étape sur l'un des deux chemins.

**Un accès, une ligne.** Codes et jetons d'une application découlent d'un même accès (`grants`). Supprimer cette ligne
coupe tout d'un coup : retrait par la personne, compte désactivé, vol détecté.

**Vol de jeton.** Chaque renouvellement remplace le jeton. Si un ancien revient, quelqu'un l'a copié, et l'accès est
coupé. Exception de dix secondes, pour l'application honnête qui n'a pas reçu la réponse.

**Mot de passe volé.** Il ne permet pas de toucher aux autres moyens de connexion : ces gestes demandent une connexion
récente et, si le compte en a un, le second moyen. Les essais sont comptés avant d'être jugés, sinon des essais
simultanés passeraient entre les mailles.

**Clés d'accès.** Elles ne valent que pour l'adresse de Sésame, ce qui déjoue les faux sites. L'appareil vérifie la
personne (empreinte, visage, code) : une clé compte donc à elle seule pour une double vérification.

**Clés de signature.** Publiées deux jours avant de servir et un jour après, car les applications gardent la liste en
mémoire. En cas de fuite, un bouton les remplace toutes immédiatement.

**Déconnexion.** Les annonces aux applications sont écrites dans la même transaction que la fin de la session, puis
envoyées avec de nouveaux essais. Une application lente ne retarde personne, un arrêt brutal n'en perd aucune.

## Limites connues

- **La certification OpenID n'a pas été passée**, ni la suite de conformité officielle lancée. À faire relire par des
  spécialistes avant de protéger quoi que ce soit d'important.
- Un jeton d'accès déjà donné reste accepté dix minutes au plus par une API qui ne vérifie que sa signature. Pour une
  coupure immédiate, elle doit interroger `/oauth/introspect`.
- Aucun e-mail n'est envoyé : l'administration remet elle-même les liens d'invitation. Elle répond aussi des adresses,
  annoncées comme vérifiées aux applications.
- Seuls le code d'autorisation, le renouvellement, le code sur un autre appareil et `client_credentials` existent. Pas
  de SAML, LDAP, SCIM, connexion par un autre fournisseur, ni jetons signés autrement qu'en RS256.
- L'attestation des clés d'accès n'est pas contrôlée : on ne peut pas imposer un modèle de clé.
- Dix essais ratés bloquent le mot de passe d'un compte un quart d'heure. Quelqu'un peut donc gêner une personne
  exprès ; sa clé d'accès, elle, continue de marcher.
- `SESAME_KEY` ne se change pas : il n'y a pas d'outil pour tout rechiffrer.
