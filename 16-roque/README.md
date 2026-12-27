# Roque : un club d'échecs en ligne

On choisit une cadence, quelqu'un s'assied en face, la pendule part. Après la partie, le moteur la relit, montre les
erreurs, et chacune devient un exercice qui revient jusqu'à ce que le bon coup soit un réflexe.

Les règles, le moteur, le classement et la pendule sont **écrits ici, sans bibliothèque d'échecs** : c'est l'objet du
projet. Des outils indépendants (python-chess, Stockfish) servent de juges.

**Stack** : Java 21, Jooby (Netty), WebSocket, PostgreSQL, Flyway, React 19, TypeScript.

## Lancer

```bash
cp .env.example .env   # puis choisir POSTGRES_PASSWORD
```

```bash
docker compose up --build
```

Ouvrir http://localhost:8093. Avec `DEMO_DATA=true`, sept membres existent : `Inès`, `Théo`, `Maud`, `Karim`, `Salomé`,
`Gaspard` et `Line`, mot de passe `demo-roque-2026`. Pour jouer contre soi-même, ouvrir deux navigateurs (ou une fenêtre
privée) et choisir la même cadence. On peut aussi jouer sans compte.

Sans Docker (Java 21, Maven, Node 22, PostgreSQL). L'interface est compilée dans les ressources du serveur, donc en premier :

```bash
cd web && npm ci && npm run build && cd ../server && mvn package -DskipTests
```

```bash
DATABASE_URL=jdbc:postgresql://localhost:5432/roque DATABASE_USER=postgres DATABASE_PASSWORD=postgres DEMO_DATA=true java -jar target/roque.jar
```

**À essayer** : préparer un coup pendant que l'autre réfléchit ; jouer au clavier (`Cf3`, ou les flèches et Entrée) ;
laisser tomber le drapeau ; les exercices d'Inès ; « Explorer d'ici » depuis n'importe quel coup.

Le moteur parle aussi UCI, pour le brancher dans un logiciel d'échecs : `java -cp target/roque.jar fr.roque.engine.Uci`.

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

Les juges extérieurs, dans `juge/` :

| Juge | Ce qu'il vérifie | Résultat |
|---|---|---|
| `regles.py` (python-chess) | Coups permis, notation, fin de partie, sur 400 parties au hasard et 60 fichiers PGN mal fichus ; rejoué à chaque `mvn verify` | 54 505 positions identiques |
| `charge.mjs`, puis `parties.py` | 300 parties en direct (600 liaisons, 294 coups/s), `kill -9` au milieu, puis relecture des parties exportées par python-chess | 0 coup perdu sur 8 822, 0 différence ; un coup arrive chez l'adversaire en 1,5 ms (99 % en moins de 10 ms) |
| `stockfish.py` | Force du moteur contre Stockfish 16 bridé | voir plus bas |

Mesures faites sur une seule machine à 4 cœurs, serveur, base et joueurs ensemble.

## Conception

**La pendule est au serveur.** Les pages affichent « ce qui restait, moins le temps écoulé depuis » et ne décident de
rien. Une échéance programmée fait tomber le drapeau même si personne ne regarde. Au temps, contre un camp qui n'a plus de
quoi mater, c'est nul. Les pendules partent quand chacun a joué une fois ; sans premier coup en une minute, la partie est annulée.

**Un coup annoncé est un coup enregistré.** Chaque partie vit en mémoire sous son verrou, et passe en base *avant* d'être
annoncée. Après un arrêt brutal, tout ce qui a été vu existe encore, et le temps de l'arrêt n'est retiré à personne.
Chaque coup porte son numéro : envoyé deux fois après une coupure, il n'est joué qu'une fois.

**Le direct n'est qu'un raccourci.** Un message contient le dernier coup et l'état ; s'il en manque un, la page s'en
aperçoit au numéro et relit tout. Une liaison muette depuis 25 secondes est remplacée.

**Les règles n'existent qu'une fois.** Le serveur envoie les coups permis ; l'interface ne sait que dessiner et lire
« Cf3 ». Rien à garder d'accord entre Java et TypeScript.

**Le moteur** (`engine/`) : plateaux de bits et tables magiques, recherche alpha-bêta avec table de transposition,
coups tueurs, réductions, élagages et extension des échecs, 2,7 millions de positions par seconde. Les niveaux 1 à 7 voient
moins loin et se trompent un peu : ils jouent mal comme des humains, pas au hasard.

| Niveau | Adversaire | Score | Force estimée (échelle de Stockfish bridé) |
|---|---|---|---|
| 8 | Stockfish 2500 | 19,5 / 24 | ≈ 2750 |
| 7 | Stockfish 1500 | 21,5 / 24 | ≈ 1870 |
| 6 | Stockfish 1320 | 17,5 / 24 | ≈ 1490 |
| 5 | Stockfish 1320 | 12,5 / 20 | ≈ 1410 |
| 4 | Stockfish 1320 | 5,5 / 20 | ≈ 1150 |

Vingt parties rapides ne donnent qu'un ordre de grandeur (± 150 points, davantage pour les scores écrasants). Stockfish ne
descend pas sous 1320 : les niveaux 1 à 3 ne sont pas mesurés.

**L'analyse** juge une perte en *chances de gain*, pas en pions : lâcher un pion quand on a une dame de plus n'est pas une
faute. Au-delà de 10 points perdus c'est une imprécision, 20 une erreur, 30 une gaffe. La file d'attente est en base.
Un exercice accepte tout coup presque aussi bon que celui du moteur, et revient après 1, 3, 7, 21 puis 60 jours.

**Le classement** suit Glicko-2, un par cadence, et redonne l'exemple publié par son auteur. Deux fins de partie
simultanées verrouillent les joueurs dans le même ordre : ni points perdus, ni blocage.

**Sécurité** : mots de passe PBKDF2, sessions gardées sous forme d'empreinte, cookie `HttpOnly` et `SameSite`, canal en direct
refusé aux autres sites, essais limités par adresse, aucune ressource extérieure (CSP).

## Limites connues

- **Un seul serveur** : les parties en cours sont en mémoire. Deux exemplaires se marcheraient dessus.
- **Aucune détection de triche** : rien n'empêche de s'aider d'un moteur. À réserver à des gens qui se font confiance.
- Pas de compensation du délai réseau : le temps du trajet est décompté à qui joue.
- Mot de passe oublié : pas d'adresse, donc pas de secours.
- Pas de messagerie, de tournois, ni de variantes comme les échecs 960. Les variantes d'un PGN importé sont ignorées.
- Le moteur n'a ni tables de finales ni bibliothèque d'ouvertures.

## Emprunts

Noms des ouvertures : [lichess-org/chess-openings](https://github.com/lichess-org/chess-openings) (domaine public, CC0),
traduits ici pour l'essentiel. Valeurs de départ de l'évaluation : tables PeSTO de Ronald Friederich. Courbe des chances de
gain et de la précision : formules publiées par Lichess. Les pièces ont été dessinées pour Roque.
