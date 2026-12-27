CREATE EXTENSION IF NOT EXISTS unaccent;
CREATE TEXT SEARCH CONFIGURATION courrier (COPY = simple);
ALTER TEXT SEARCH CONFIGURATION courrier ALTER MAPPING FOR hword, hword_part, word WITH unaccent, simple;

CREATE TABLE domains (
  name text PRIMARY KEY CHECK (name = lower(name)),
  selector text NOT NULL,
  private_key text NOT NULL,
  created timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE accounts (
  id bigserial PRIMARY KEY,
  email text NOT NULL UNIQUE CHECK (email = lower(email)),
  name text NOT NULL,
  password text NOT NULL,
  admin boolean NOT NULL DEFAULT false,
  -- Augmente à chaque changement dans la boîte. Sa ligne sert de verrou : les changements d'une boîte sont en file, donc
  -- lus dans l'ordre par les autres sessions.
  version bigint NOT NULL DEFAULT 1,
  signature text NOT NULL DEFAULT '',
  away_until timestamptz,
  away_subject text NOT NULL DEFAULT '',
  away_text text NOT NULL DEFAULT ''
);
-- Une adresse peut mener à plusieurs personnes ; « @domaine » reçoit tout ce qui n'a pas d'autre destinataire.
CREATE TABLE aliases (
  address text NOT NULL CHECK (address = lower(address)),
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  PRIMARY KEY (address, account)
);
CREATE TABLE sessions (
  hash bytea PRIMARY KEY,
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  expires timestamptz NOT NULL
);
CREATE TABLE app_passwords (
  id bigserial PRIMARY KEY,
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  name text NOT NULL,
  hash bytea NOT NULL UNIQUE,
  created timestamptz NOT NULL DEFAULT now(),
  used timestamptz
);
CREATE TABLE folders (
  id bigserial PRIMARY KEY,
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  name text NOT NULL,
  role text CHECK (role IN ('inbox', 'drafts', 'sent', 'archive', 'junk', 'trash')),
  validity bigint NOT NULL DEFAULT extract(epoch FROM clock_timestamp())::bigint,
  next bigint NOT NULL DEFAULT 1,
  subscribed boolean NOT NULL DEFAULT true,
  UNIQUE (account, name),
  UNIQUE (account, role)
);
-- Ce qui ne change jamais, partagé entre les copies d'un même message.
CREATE TABLE contents (
  id bigserial PRIMARY KEY,
  raw bytea NOT NULL,
  head int NOT NULL,
  message_id text,
  refs text[] NOT NULL,
  subject text NOT NULL,
  from_name text,
  from_address text NOT NULL,
  recipients text NOT NULL,
  sent timestamptz,
  sent_day date,
  body text NOT NULL,
  attachments int NOT NULL,
  envelope text NOT NULL,
  structure text NOT NULL,
  -- Ce que disaient SPF, DKIM et DMARC à l'arrivée. Vide pour un message écrit ici.
  trust text,
  words tsvector NOT NULL
);
-- Sans compression, on lit le début d'un gros message (ses en-têtes) sans lire le reste.
ALTER TABLE contents ALTER COLUMN raw SET STORAGE EXTERNAL;
CREATE INDEX ON contents (message_id);
CREATE INDEX ON contents USING gin (words);
CREATE INDEX ON contents USING gin (refs);
CREATE TABLE messages (
  id bigserial PRIMARY KEY,
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  folder bigint NOT NULL REFERENCES folders ON DELETE CASCADE,
  uid bigint NOT NULL,
  content bigint NOT NULL REFERENCES contents,
  thread bigint NOT NULL,
  flags text[] NOT NULL DEFAULT '{}',
  received timestamptz NOT NULL,
  -- Mis dans ce dossier : c'est de là que compte le délai avant de vider la corbeille.
  filed timestamptz NOT NULL DEFAULT now(),
  version bigint NOT NULL,
  UNIQUE (folder, uid)
);
CREATE INDEX ON messages (folder, received DESC);
CREATE INDEX ON messages (folder, version);
CREATE INDEX ON messages (account, thread);
CREATE INDEX ON messages (content);
CREATE SEQUENCE threads;
-- Ce qui a quitté un dossier, pour le dire aux logiciels connectés.
CREATE TABLE removed (
  folder bigint NOT NULL REFERENCES folders ON DELETE CASCADE,
  uid bigint NOT NULL,
  version bigint NOT NULL,
  at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (folder, uid)
);
CREATE INDEX ON removed (folder, version);
CREATE TABLE outbox (
  id bigserial PRIMARY KEY,
  account bigint REFERENCES accounts ON DELETE CASCADE,
  -- Vide pour une réponse automatique : si elle ne passe pas, personne n'est prévenu.
  sender text NOT NULL,
  recipient text NOT NULL,
  content bigint NOT NULL REFERENCES contents,
  -- La copie dans « Envoyés », quand le message a été écrit dans le webmail.
  message bigint,
  created timestamptz NOT NULL DEFAULT now(),
  next timestamptz NOT NULL,
  attempts int NOT NULL DEFAULT 0,
  error text
);
CREATE INDEX ON outbox (next);
CREATE INDEX ON outbox (content);
CREATE INDEX ON outbox (message);
CREATE TABLE sent_log (account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE, at timestamptz NOT NULL DEFAULT now(), recipients int NOT NULL);
CREATE INDEX ON sent_log (account, at);
CREATE TABLE rules (
  id bigserial PRIMARY KEY,
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  field text NOT NULL CHECK (field IN ('from', 'to', 'subject')),
  contains text NOT NULL,
  folder bigint REFERENCES folders ON DELETE CASCADE,
  read boolean NOT NULL DEFAULT false,
  star boolean NOT NULL DEFAULT false
);
CREATE TABLE away_replies (account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE, address text NOT NULL, at timestamptz NOT NULL, PRIMARY KEY (account, address));
CREATE TABLE contacts (account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE, address text NOT NULL, name text, uses int NOT NULL DEFAULT 1, last timestamptz NOT NULL DEFAULT now(), images boolean NOT NULL DEFAULT false, PRIMARY KEY (account, address));
CREATE TABLE uploads (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  account bigint NOT NULL REFERENCES accounts ON DELETE CASCADE,
  name text NOT NULL, type text NOT NULL, data bytea NOT NULL,
  created timestamptz NOT NULL DEFAULT now()
);
