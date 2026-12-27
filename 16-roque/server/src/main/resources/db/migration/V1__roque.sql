CREATE TABLE players (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name text NOT NULL,
  password text,                      -- null : quelqu'un de passage, sans compte
  created timestamptz NOT NULL DEFAULT now(),
  letters text NOT NULL DEFAULT 'fr'  -- notation affichée : fr (C, F, T, D, R) ou en (N, B, R, Q, K)
);
CREATE UNIQUE INDEX players_name ON players (lower(name));
CREATE TABLE sessions (token bytea PRIMARY KEY, player bigint NOT NULL REFERENCES players ON DELETE CASCADE, expires timestamptz NOT NULL);
CREATE TABLE ratings (
  player bigint NOT NULL REFERENCES players ON DELETE CASCADE,
  pace text NOT NULL,                 -- bullet, blitz, rapide
  rating double precision NOT NULL, deviation double precision NOT NULL, volatility double precision NOT NULL,
  games int NOT NULL DEFAULT 0, last timestamptz NOT NULL,
  PRIMARY KEY (player, pace)
);
CREATE INDEX ratings_top ON ratings (pace, rating DESC);

CREATE TABLE games (
  id text PRIMARY KEY,
  white bigint REFERENCES players ON DELETE SET NULL, black bigint REFERENCES players ON DELETE SET NULL,
  white_name text NOT NULL, black_name text NOT NULL,
  level int,                          -- l'ordinateur joue, à ce niveau
  minutes numeric, increment int,     -- null : sans pendule
  pace text, rated boolean NOT NULL DEFAULT false,
  start text NOT NULL, moves text NOT NULL DEFAULT '', plies int NOT NULL DEFAULT 0,
  clocks int[] NOT NULL DEFAULT '{}', -- ce qui restait, en ms, à qui venait de jouer
  white_ms bigint, black_ms bigint, turn_at timestamptz,
  draw_offer smallint,                -- 0 : les blancs proposent, 1 : les noirs
  status text NOT NULL DEFAULT 'playing', -- playing, white, black, draw, aborted, other
  reason text,
  eco text, opening text,
  white_rating int, black_rating int, white_gain int, black_gain int,
  owner bigint REFERENCES players ON DELETE CASCADE, tags json, -- partie importée ; json et non jsonb, qui perdrait l'ordre
  rematch text,
  created timestamptz NOT NULL DEFAULT now(), ended timestamptz,
  analysis jsonb, analysing timestamptz
);
CREATE INDEX games_white ON games (white, created DESC);
CREATE INDEX games_black ON games (black, created DESC);
CREATE INDEX games_owner ON games (owner, created DESC) WHERE owner IS NOT NULL;
CREATE INDEX games_playing ON games (id) WHERE status = 'playing';
CREATE INDEX games_analysing ON games (analysing) WHERE analysing IS NOT NULL;

-- Ce qui a été joué dans chaque position, pour l'explorateur.
CREATE TABLE positions (hash bigint NOT NULL, move text NOT NULL, game text NOT NULL REFERENCES games ON DELETE CASCADE, result smallint NOT NULL, PRIMARY KEY (hash, move, game));

CREATE TABLE challenges (
  id text PRIMARY KEY, player bigint NOT NULL REFERENCES players ON DELETE CASCADE,
  minutes numeric, increment int, rated boolean NOT NULL, color text NOT NULL,
  game text REFERENCES games ON DELETE CASCADE, created timestamptz NOT NULL DEFAULT now()
);

-- Les erreurs de chacun, à rejouer jusqu'à trouver le bon coup sans hésiter.
CREATE TABLE exercises (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  player bigint NOT NULL REFERENCES players ON DELETE CASCADE,
  game text NOT NULL REFERENCES games ON DELETE CASCADE, ply int NOT NULL,
  fen text NOT NULL, played text NOT NULL, best text NOT NULL, line text NOT NULL, score int NOT NULL,
  streak int NOT NULL DEFAULT 0, due timestamptz NOT NULL DEFAULT now(),
  UNIQUE (player, game, ply)
);
CREATE INDEX exercises_due ON exercises (player, due);
