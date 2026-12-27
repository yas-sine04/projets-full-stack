CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE users (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email         text NOT NULL,
  name          text NOT NULL CHECK (length(name) BETWEEN 1 AND 80),
  password_hash text NOT NULL,
  role          text NOT NULL DEFAULT 'member' CHECK (role IN ('member', 'admin')),
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX users_email_unique ON users (lower(email));

-- Seule l'empreinte du jeton est stockée : une fuite de la table ne donne accès à aucune session.
CREATE TABLE sessions (
  token_hash bytea PRIMARY KEY,
  user_id    bigint NOT NULL REFERENCES users ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);
CREATE INDEX sessions_expires_at ON sessions (expires_at);

-- Horaires en minutes depuis minuit, heure locale. L'ouverture est bornée à 04:00 minimum :
-- les changements d'heure ont lieu avant, donc aucune heure réservable n'est ambiguë ou inexistante.
CREATE TABLE rooms (
  id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name      text NOT NULL CHECK (length(name) BETWEEN 1 AND 60),
  capacity  integer NOT NULL CHECK (capacity BETWEEN 1 AND 500),
  equipment text[] NOT NULL DEFAULT '{}',
  opens_at  integer NOT NULL DEFAULT 480 CHECK (opens_at >= 240 AND opens_at % 15 = 0),
  closes_at integer NOT NULL DEFAULT 1200 CHECK (closes_at <= 1425 AND closes_at % 15 = 0),
  active    boolean NOT NULL DEFAULT true,
  CHECK (opens_at < closes_at)
);
CREATE UNIQUE INDEX rooms_name_unique ON rooms (lower(name));

CREATE TABLE bookings (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  room_id      bigint NOT NULL REFERENCES rooms,
  user_id      bigint NOT NULL REFERENCES users,
  series_id    uuid,
  title        text NOT NULL CHECK (length(title) BETWEEN 1 AND 120),
  during       tstzrange NOT NULL CHECK (NOT isempty(during) AND NOT lower_inf(during) AND NOT upper_inf(during)),
  created_at   timestamptz NOT NULL DEFAULT now(),
  cancelled_at timestamptz,
  -- Garantie ultime : deux réservations actives d'une même salle ne peuvent pas se chevaucher,
  -- quel que soit le code applicatif qui écrit dans la table.
  CONSTRAINT bookings_no_overlap EXCLUDE USING gist (room_id WITH =, during WITH &&)
    WHERE (cancelled_at IS NULL)
);
CREATE INDEX bookings_user ON bookings (user_id, lower(during)) WHERE cancelled_at IS NULL;
CREATE INDEX bookings_series ON bookings (series_id) WHERE series_id IS NOT NULL;
