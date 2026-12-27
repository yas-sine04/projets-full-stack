# Pli : un serveur de courrier complet, avec son webmail

Pli reçoit, garde et envoie le courrier de vos domaines. On le lit dans le navigateur, ou avec Thunderbird, un iPhone,
n'importe quel logiciel : il parle les vrais protocoles (**SMTP**, **IMAP**), signe ce qui part et vérifie qui écrit
(**DKIM, SPF, DMARC**).

Ces protocoles, le format des messages et les signatures sont **écrits ici, sans bibliothèque de courrier** : c'est
l'objet du projet. Des outils indépendants servent de juges.

**Stack** : Java 21 (threads virtuels), Undertow, PostgreSQL, Flyway, jsoup, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8092. Avec `DEMO_DATA=true` : `nora@lesateliers.example` (administre) et
`sami@lesateliers.example`, mot de passe `demo-pli-2026`. Ouvrir les deux, chacun dans un navigateur, et s'écrire.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL). L'interface est compilée dans les ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/pli DATABASE_USER=postgres DATABASE_PASSWORD=postgres DEMO_DATA=true java -jar target/pli.jar
```

**À essayer** : `?` pour les raccourcis ; annuler un envoi ; le faux message de la banque dans « Indésirables » ;
chercher `de:mairie avec:pièce` ; brancher Thunderbird avec les ports de « Réglages, Logiciels ».

## Mettre en service

1. Une machine avec une adresse fixe, dont le **nom inverse** (réglé chez l'hébergeur) est `MAIL_HOST`, et le port 25 ouvert
   dans les deux sens. Beaucoup d'hébergeurs le ferment : demander, ou passer par `RELAY_HOST`.
2. Dans `.env` : `MAIL_HOST`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `DEMO_DATA=false`, les ports standard et un certificat.
3. Mettre le webmail (8092) derrière un proxy https, avec `TRUST_PROXY=true`.
4. « Administration, Domaines » donne les quatre enregistrements DNS à publier et vérifie qu'ils y sont.

Tout est dans PostgreSQL, y compris les clés de signature : c'est cette base qu'il faut sauvegarder, et protéger.

## Tester

```bash
cd server && TEST_DATABASE_URL=postgresql://postgres:postgres@localhost:5432/postgres mvn verify
```

```bash
cd web && npm test
```

```bash
cd e2e && npm ci && npx playwright install chromium && npm test   # après avoir compilé web puis server
```

Le plus parlant est ce que disent les autres programmes :

| Juge | Ce qui est comparé |
| --- | --- |
| Suite officielle d'openspf | les 203 cas de SPF, rejoués par `mvn verify` |
| dkimpy | 300 messages signés, dont une partie abîmée : mêmes verdicts ; et il valide les signatures de Pli |
| Dovecot 2.4 | plus de 17 000 réponses IMAP sur 684 messages, dont beaucoup volontairement tordus |
| Python (smtplib, imaplib, email) | envoi, remise et relecture sans un octet de différence |

Avec Dovecot, les seuls écarts sont voulus : la fin de ligne qui précède un séparateur appartient au séparateur
(RFC 2046), et quatre ou cinq réponses par essai portent sur des en-têtes invalides, compris autrement. Quelques messages exclus sont nommés dans `juge/dovecot.py`.
Les juges se relancent à la main ; l'en-tête de chaque script dit comment.

Mesuré sur une machine de développement partagée avec le client de l'essai, à prendre comme un ordre de grandeur :

| Essai | Résultat |
| --- | --- |
| Réception de messages de 3,5 ko, 8 connexions | environ 325 par seconde |
| Quatre `kill -9` en pleine réception | aucun message accepté perdu, aucun en double |
| Boîte de 5 900 messages : ouvrir la liste / chercher | 24 ms / 85 ms |
| La même en IMAP : tous les en-têtes / 5 000 messages entiers | 0,2 s / 1 s |

## Conception

- **Accepter, c'est promettre** : « 250 » n'est répondu qu'une fois le message enregistré. Il est écrit une fois,
  même pour plusieurs destinataires.
- **Une seule porte vers la boîte** (`Mailbox.change`) : webmail, IMAP et réception passent par la même transaction, qui
  numérote chaque changement. C'est ce qui permet à IMAP de rester cohérent et au webmail de se mettre à jour seul.
- **Envoyer** (`Outbox`) : les envois sont en base, pris avec un bail. Un refus passager est retenté pendant trois jours,
  un refus définitif revient à l'auteur. « Annuler » est un départ retardé de dix secondes, pas un rappel.
- **Vérifier** (`trust/`) : un message dont le domaine demande le rejet est refusé ; la quarantaine va aux
  indésirables, avec un avertissement clair. Les retours à la ligne ambigus sont refusés (contrebande SMTP), comme les
  commandes glissées avant STARTTLS.
- **Lire du HTML sans risque** : nettoyé côté serveur, puis affiché dans un cadre sans script. Les images distantes, qui
  trahissent la lecture, attendent l'accord.
- **Mots de passe** : un par logiciel, tiré au hasard et retirable. Celui du webmail n'ouvre ni IMAP ni SMTP.

## Limites connues

- Contre les indésirables, seulement SPF, DKIM et DMARC : pas d'analyse du contenu, pas de liste noire, pas d'antivirus.
  Exposé sur Internet, il recevra du pourriel. Un message sans DMARC n'est ni bloqué ni signalé.
- On écrit en texte simple ; le HTML se lit, mais ne se compose pas.
- La recherche IMAP dans le corps relit les messages un à un ; celle du webmail a un index.
- Un arrêt brutal juste entre l'accord du serveur d'en face et son enregistrement renvoie ce message une seconde fois.
- Le chiffrement entre serveurs est « au mieux » : ni MTA-STS ni DANE. Si un serveur annonce TLS mais échoue à
  l'ouvrir, Pli réessaie plus tard au lieu d'envoyer en clair.
- D'IMAP manquent CONDSTORE, le tri et les dossiers partagés ; le compteur « RECENT » vaut toujours 0. Pas de CalDAV ni CardDAV.
- Les clés DKIM ne sont pas chiffrées dans la base, et leur remplacement n'est pas prévu.
- Pas de quota par boîte.
- Jamais mis en service sur Internet : tout a été essayé contre des serveurs et un DNS locaux. La CI n'a pas encore
  tourné sur GitHub.
