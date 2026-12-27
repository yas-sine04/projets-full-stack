CREATE TABLE account (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email         text NOT NULL,
  password_hash text NOT NULL
);
CREATE UNIQUE INDEX account_email_unique ON account (lower(email));

CREATE TABLE session (
  -- Empreinte du jeton : lire la base ne permet pas de se connecter.
  token_hash bytea PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);
CREATE INDEX session_expiry ON session (expires_at);

CREATE TABLE plan (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  -- Une journée est toujours lue et écrite en entier, d'où un document plutôt que des tables par livraison.
  content    jsonb NOT NULL,
  -- Correspond toujours à content : toute modification des données l'efface.
  solution   jsonb,
  version    bigint NOT NULL DEFAULT 0,
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX plan_by_account ON plan (account_id, updated_at DESC);
