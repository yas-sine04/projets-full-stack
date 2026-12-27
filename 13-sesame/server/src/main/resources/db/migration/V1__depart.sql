-- Aucun secret n'est lisible ici : les jetons sont gardés sous forme d'empreinte, et ce qui doit
-- pouvoir être relu (clés de signature, secrets TOTP) est chiffré avec SESAME_KEY.

CREATE TABLE users (
  id uuid PRIMARY KEY,
  email text NOT NULL,
  name text NOT NULL,
  password text,
  admin boolean NOT NULL DEFAULT false,
  disabled boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL
);
CREATE UNIQUE INDEX users_email ON users (lower(email));

CREATE TABLE groups (id uuid PRIMARY KEY, name text NOT NULL);
CREATE UNIQUE INDEX groups_name ON groups (lower(name));
CREATE TABLE members (
  group_id uuid NOT NULL REFERENCES groups ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  PRIMARY KEY (group_id, user_id)
);
CREATE INDEX members_user ON members (user_id);

CREATE TABLE passkeys (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  credential bytea NOT NULL UNIQUE,
  public_key bytea NOT NULL,
  sign_count bigint NOT NULL,
  synced boolean NOT NULL,
  name text NOT NULL,
  created_at timestamptz NOT NULL,
  used_at timestamptz
);
CREATE INDEX passkeys_user ON passkeys (user_id);

CREATE TABLE totp (
  user_id uuid PRIMARY KEY REFERENCES users ON DELETE CASCADE,
  secret bytea NOT NULL,
  confirmed boolean NOT NULL DEFAULT false,
  last_step bigint NOT NULL DEFAULT 0 -- un code ne sert qu'une fois
);
CREATE TABLE recovery_codes (
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  hash bytea NOT NULL,
  PRIMARY KEY (user_id, hash)
);

-- Secrets à usage unique et de courte durée : invitation, seconde étape de connexion, défi de clé d'accès.
CREATE TABLE tickets (
  hash bytea PRIMARY KEY,
  purpose text NOT NULL CHECK (purpose IN ('LINK', 'SECOND', 'PASSKEY_LOGIN', 'PASSKEY_ADD')),
  user_id uuid REFERENCES users ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);

CREATE TABLE sessions (
  id uuid PRIMARY KEY, -- le « sid » donné aux applications
  hash bytea NOT NULL UNIQUE,
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  methods text[] NOT NULL,
  created_at timestamptz NOT NULL,
  authenticated_at timestamptz NOT NULL,
  seen_at timestamptz NOT NULL,
  ip text NOT NULL,
  agent text NOT NULL
);
CREATE INDEX sessions_user ON sessions (user_id);

CREATE TABLE clients (
  id text PRIMARY KEY,
  name text NOT NULL,
  secret bytea, -- NULL : application publique, sans secret (mobile, navigateur, terminal)
  redirect_uris text[] NOT NULL,
  logout_uris text[] NOT NULL,
  notice_uri text,
  audience text,
  service boolean NOT NULL,      -- client_credentials
  device boolean NOT NULL,       -- code à saisir sur un autre appareil
  trusted boolean NOT NULL,      -- pas de demande d'accord
  strong boolean NOT NULL,       -- double vérification exigée
  everyone boolean NOT NULL,     -- sinon, réservée à client_groups
  created_at timestamptz NOT NULL
);
CREATE TABLE client_groups (
  client_id text NOT NULL REFERENCES clients ON DELETE CASCADE,
  group_id uuid NOT NULL REFERENCES groups ON DELETE CASCADE,
  PRIMARY KEY (client_id, group_id)
);

CREATE TABLE consents (
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  client_id text NOT NULL REFERENCES clients ON DELETE CASCADE,
  scopes text[] NOT NULL,
  given_at timestamptz NOT NULL,
  PRIMARY KEY (user_id, client_id)
);

-- Demande d'une application, le temps que la personne se connecte et donne son accord.
CREATE TABLE requests (
  hash bytea PRIMARY KEY,
  client_id text REFERENCES clients ON DELETE CASCADE,
  kind text NOT NULL CHECK (kind IN ('LOGIN', 'LOGOUT')),
  redirect_uri text,
  scopes text[] NOT NULL,
  state text,
  nonce text,
  challenge text,
  prompt text[] NOT NULL,
  max_age bigint,
  login_hint text,
  created_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL
);

-- Un accès donné à une application. Le supprimer coupe tous les jetons qui en viennent.
CREATE TABLE grants (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  client_id text NOT NULL REFERENCES clients ON DELETE CASCADE,
  session_id uuid, -- sans clé étrangère : un accès hors connexion survit à sa session
  scopes text[] NOT NULL,
  methods text[] NOT NULL,
  authenticated_at timestamptz NOT NULL,
  nonce text,
  created_at timestamptz NOT NULL,
  used_at timestamptz NOT NULL
);
CREATE INDEX grants_user ON grants (user_id);
CREATE INDEX grants_session ON grants (session_id);

CREATE TABLE codes (
  hash bytea PRIMARY KEY,
  grant_id uuid NOT NULL REFERENCES grants ON DELETE CASCADE,
  redirect_uri text NOT NULL,
  challenge text,
  expires_at timestamptz NOT NULL,
  used_at timestamptz
);
CREATE TABLE refresh_tokens (
  hash bytea PRIMARY KEY,
  grant_id uuid NOT NULL REFERENCES grants ON DELETE CASCADE,
  expires_at timestamptz NOT NULL,
  used_at timestamptz
);
CREATE INDEX codes_grant ON codes (grant_id);
CREATE INDEX refresh_tokens_grant ON refresh_tokens (grant_id);

CREATE TABLE devices (
  hash bytea PRIMARY KEY,
  user_code text NOT NULL UNIQUE,
  client_id text NOT NULL REFERENCES clients ON DELETE CASCADE,
  scopes text[] NOT NULL,
  state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'ALLOWED', 'DENIED')),
  grant_id uuid REFERENCES grants ON DELETE CASCADE,
  polled_at timestamptz,
  expires_at timestamptz NOT NULL
);

CREATE TABLE signing_keys (
  id text PRIMARY KEY,
  public_key bytea NOT NULL,
  private_key bytea NOT NULL,
  starts_at timestamptz NOT NULL
);

-- Déconnexions à annoncer aux applications, gardées jusqu'à ce qu'elles répondent.
CREATE TABLE notices (
  id uuid PRIMARY KEY,
  client_id text NOT NULL REFERENCES clients ON DELETE CASCADE,
  user_id uuid NOT NULL,
  session_id uuid NOT NULL,
  attempts int NOT NULL DEFAULT 0,
  next_at timestamptz NOT NULL
);
CREATE INDEX notices_next ON notices (next_at);

CREATE TABLE failures (key text NOT NULL, at timestamptz NOT NULL);
CREATE INDEX failures_key ON failures (key, at);

CREATE TABLE events (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  at timestamptz NOT NULL,
  kind text NOT NULL,
  user_id uuid,   -- la personne concernée, sans clé étrangère : le journal reste
  actor_id uuid,  -- qui a agi, si ce n'est pas elle
  client_id text,
  ip text,
  agent text,
  detail text
);
CREATE INDEX events_user ON events (user_id, id DESC);
