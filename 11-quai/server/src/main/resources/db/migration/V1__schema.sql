CREATE TABLE account (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email text NOT NULL,
  name text NOT NULL,
  password_hash text NOT NULL
);
CREATE UNIQUE INDEX account_email ON account (lower(email));

CREATE TABLE session (
  token_hash bytea PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);

-- Un fichier d'horaires importé, gardé tel quel : chaque serveur le relit pour bâtir son réseau en mémoire.
CREATE TABLE feed (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name text NOT NULL,
  imported_at timestamptz NOT NULL DEFAULT now(),
  starts date NOT NULL,
  ends date NOT NULL,
  stops int NOT NULL,
  lines int NOT NULL,
  trips int NOT NULL,
  warnings jsonb NOT NULL,
  active boolean NOT NULL DEFAULT false,
  file bytea NOT NULL
);
-- Déjà compressé : inutile d'essayer encore.
ALTER TABLE feed ALTER COLUMN file SET STORAGE EXTERNAL;
CREATE UNIQUE INDEX feed_active ON feed (active) WHERE active;

-- Les identifiants sont ceux du fichier GTFS, et non des clés : une perturbation survit au changement d'horaires.
CREATE TABLE disruption (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  kind text NOT NULL CHECK (kind IN ('CANCEL', 'DELAY', 'CLOSE', 'INFO')),
  trip text,
  day date,
  minutes int CHECK (minutes BETWEEN 1 AND 600),
  from_stop text,
  station text,
  line text,
  starts timestamptz,
  ends timestamptz,
  message text NOT NULL DEFAULT '',
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (trip, day),
  CHECK (kind NOT IN ('CANCEL', 'DELAY') OR trip IS NOT NULL AND day IS NOT NULL),
  CHECK ((kind = 'DELAY') = (minutes IS NOT NULL)),
  CHECK (kind <> 'CLOSE' OR station IS NOT NULL),
  CHECK (kind NOT IN ('CLOSE', 'INFO') OR starts < ends AND ends IS NOT NULL)
);

-- Prévient tous les serveurs, au moment où la transaction est validée.
CREATE FUNCTION announce() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_notify('quai', '');
  RETURN NULL;
END $$;
CREATE TRIGGER disruption_changed AFTER INSERT OR UPDATE OR DELETE ON disruption FOR EACH STATEMENT EXECUTE FUNCTION announce();
CREATE TRIGGER feed_changed AFTER UPDATE OF active ON feed FOR EACH STATEMENT EXECUTE FUNCTION announce();
