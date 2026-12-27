# Silo : stockage d'objets compatible S3

Silo range des fichiers sur plusieurs disques et parle le protocole S3 : l'outil `aws`, boto3 ou le SDK d'Amazon s'y
connectent sans rien changer d'autre que l'adresse. Avec six disques, **deux peuvent mourir en même temps sans qu'un
octet soit perdu**, et ce qui manque est refabriqué tout seul.

Il n'y a **ni base de données, ni serveur annexe** : le code correcteur (Reed-Solomon), le journal répliqué et
l'authentification d'Amazon (SigV4) sont écrits ici.

**Stack** : Java 21, Jetty 12 (sans servlet), Jackson, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir SILO_ROOT_SECRET
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8089 et se connecter avec la clé et le secret choisis. Avec `DEMO_DATA=true`, trois
compartiments sont déjà remplis. Depuis un terminal :

```bash
AWS_ACCESS_KEY_ID=admin AWS_SECRET_ACCESS_KEY=... AWS_DEFAULT_REGION=us-east-1 \
aws --endpoint-url http://localhost:8089 s3 sync mon-dossier s3://sauvegardes/mon-dossier
```

Sans Docker (Java 21, Maven, Node 22). L'interface est compilée dans les ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
SILO_DISKS=/tmp/d1,/tmp/d2,/tmp/d3,/tmp/d4,/tmp/d5,/tmp/d6 SILO_ROOT_KEY=admin SILO_ROOT_SECRET=un-secret-assez-long \
DEMO_DATA=true java -jar target/silo.jar
```

**À essayer** : ouvrir « Disques », puis effacer le contenu de deux dossiers de disques pendant que le serveur tourne
(`rm -rf /tmp/d2/* /tmp/d5/*`). Tout reste lisible ; « Utiliser ce disque » les remplit à nouveau.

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

Les contrôles les plus parlants :

- **Deux disques malmenés au hasard** (`StoreTest`) : pendant des écritures simultanées, deux disques disparaissent,
  reviennent, sont vidés ou voient leurs octets modifiés, et le serveur redémarre. Tout ce qui a été confirmé doit être
  relu à l'identique.
- **Le vrai client d'Amazon** (`S3Test`) : le SDK Java officiel, avec envois en parties, historique, sommes de contrôle,
  conditions et liens signés. La signature est aussi comparée aux exemples publiés par Amazon.

Essayé à la main, hors de la CI : `aws` et boto3 (envoi, synchronisation, parties, liens), et `kill -9` en pleine charge
à quatre reprises, dont une avec deux disques détruits en même temps : aucune écriture confirmée n'a manqué.

Débits mesurés sur une machine de développement où les « disques » sont six dossiers du même SSD, avec un fichier de
1 Go : envoi 260 Mo/s, lecture 1,6 Go/s, et 780 Mo/s avec deux disques absents. En petits objets, 24 clients obtiennent
environ 400 écritures par seconde, de 55 ms en médiane. Ces chiffres ne se transposent pas à de vrais disques séparés.

## Conception

**Contenus.** Un objet est coupé en bandes de 1 Mio, chaque bande en `k` morceaux auxquels s'ajoutent `m` morceaux de
secours calculés ; n'importe quels `k` morceaux suffisent. Six disques avec `m = 2` coûtent 50 % de place en plus, contre
200 % pour trois copies. Chaque morceau porte sa somme de contrôle : un disque qui *ment* est traité comme un disque
absent, et réparé.

**Catalogue.** Noms, versions, clés et droits tiennent en mémoire et ne sont modifiés que par un journal, recopié sur
tous les disques. Une écriture est confirmée quand une majorité de disques l'a vraiment enregistrée (`fsync`). Les
demandes simultanées partagent le même enregistrement. Au démarrage, la fin du journal est choisie comme dans Raft, par
époque puis position : une écriture confirmée est toujours retrouvée, un disque en retard ne peut pas l'effacer.

**Ordre des opérations.** Le contenu est écrit d'abord, son nom ensuite. Un arrêt brutal laisse au pire des morceaux
sans nom, balayés plus tard, jamais un nom sans contenu.

**Réparation.** Les disques sont surveillés chaque seconde. Celui qui revient reçoit ce qu'il a manqué. Un disque *vide*
à la place d'un disque connu attend un accord : ce peut être un montage oublié. Tout est relu une fois par semaine, car
un secteur abîmé que personne ne lit ne se signale pas.

**Console.** Elle utilise les liens signés de S3 pour envoyer et télécharger : le navigateur suit le même chemin que les
autres clients. Comme les objets sont servis depuis la même adresse, ils portent `Content-Security-Policy: sandbox` : une
page HTML déposée ne peut pas agir au nom de la personne connectée.

## Limites connues

- **Un seul serveur** : il survit à la mort de disques, pas à celle de la machine.
- Le nombre de disques et la tolérance sont fixés au premier démarrage. Pour les changer, copier vers un nouveau Silo.
- Le catalogue doit tenir en mémoire vive : c'est le nombre d'objets qui limite, pas leur taille.
- Les contenus et les secrets des clés (sauf celui de la clé principale, jamais écrit) sont **en clair** sur les disques :
  S3 exige du serveur qu'il connaisse le secret. Chiffrer les disques eux-mêmes si besoin.
- Pas de https : placer Silo derrière un proxy qui conserve l'en-tête `Host`, sans quoi les signatures sont refusées.
- Absents de S3 : ACL et politiques (remplacées par des droits par clé), CORS, chiffrement côté serveur, verrouillage
  d'objets, notifications, réplication. Des règles de cycle de vie, seules l'expiration et l'abandon des envois
  inachevés existent. 5 Gio au plus par envoi simple, comme chez Amazon.
