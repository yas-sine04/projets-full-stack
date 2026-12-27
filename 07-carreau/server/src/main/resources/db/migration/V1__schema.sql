CREATE TABLE account (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email         text NOT NULL,
  name          text NOT NULL,
  password_hash text NOT NULL
);
CREATE UNIQUE INDEX account_email ON account (lower(email));

CREATE TABLE session (
  token_hash bytea PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account,
  expires_at timestamptz NOT NULL
);

CREATE TABLE book (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  title      text NOT NULL,
  version    bigint NOT NULL DEFAULT 0,
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE member (
  book_id    bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  account_id bigint NOT NULL REFERENCES account,
  role       text NOT NULL CHECK (role IN ('OWNER', 'EDITOR', 'VIEWER')),
  PRIMARY KEY (book_id, account_id)
);
CREATE INDEX member_by_account ON member (account_id);

-- Un lien par rôle et par classeur. En créer un nouveau remplace le précédent.
CREATE TABLE link (
  book_id    bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  role       text NOT NULL CHECK (role IN ('EDITOR', 'VIEWER')),
  token_hash bytea NOT NULL UNIQUE,
  PRIMARY KEY (book_id, role)
);

-- Seuls les contenus saisis sont enregistrés : les valeurs se recalculent.
CREATE TABLE cell (
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  "row"   smallint NOT NULL,
  col     smallint NOT NULL,
  input   text NOT NULL CHECK (input <> ''),
  PRIMARY KEY (book_id, "row", col)
);

-- Journal des modifications. L'identifiant choisi par le navigateur évite d'appliquer deux fois une modification
-- renvoyée après une coupure. Les insertions et suppressions servent à adapter les modifications en retard.
CREATE TABLE operation (
  book_id    bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  version    bigint NOT NULL,
  op_id      uuid NOT NULL,
  axis       text CHECK (axis IN ('ROW', 'COL')),
  inserted   boolean,
  position   smallint,
  amount     smallint,
  applied_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (book_id, version),
  UNIQUE (book_id, op_id)
);
