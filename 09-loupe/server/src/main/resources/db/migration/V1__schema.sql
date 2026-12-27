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

CREATE TABLE collection (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id bigint NOT NULL REFERENCES account,
  name text NOT NULL
);

CREATE TABLE member (
  collection_id bigint NOT NULL REFERENCES collection ON DELETE CASCADE,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  role text NOT NULL CHECK (role IN ('READER', 'EDITOR', 'OWNER')),
  PRIMARY KEY (collection_id, account_id)
);
CREATE INDEX member_account ON member (account_id);

CREATE TABLE document (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  collection_id bigint NOT NULL REFERENCES collection ON DELETE CASCADE,
  title text NOT NULL,
  file_name text NOT NULL,
  size bigint NOT NULL,
  sha256 bytea NOT NULL,
  added_by bigint REFERENCES account ON DELETE SET NULL,
  added_at timestamptz NOT NULL DEFAULT now(),
  status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'READY', 'FAILED')),
  attempts int NOT NULL DEFAULT 0,
  -- Pourquoi la lecture a échoué, ou ce qu'il faut savoir du résultat.
  note text,
  type int NOT NULL DEFAULT 0,
  day date,
  pages int NOT NULL DEFAULT 0,
  -- Texte extrait, pages séparées par un saut de page.
  body text NOT NULL DEFAULT '',
  -- Le même fichier n'entre qu'une fois dans une collection.
  UNIQUE (collection_id, sha256)
);
CREATE INDEX document_pending ON document (id) WHERE status = 'PENDING';

-- Documents dont l'index n'a pas encore le dernier état, y compris ceux qui n'existent plus.
CREATE TABLE index_task (
  document_id bigint PRIMARY KEY,
  version bigint NOT NULL
);
CREATE SEQUENCE index_version;

-- Dernier index connu : s'il a disparu, a été remplacé ou ne correspond plus, tout est réindexé.
CREATE TABLE index_state (
  one boolean PRIMARY KEY DEFAULT true CHECK (one),
  id uuid NOT NULL,
  generation bigint NOT NULL
);

-- Fichiers à effacer du disque.
CREATE TABLE removed_file (document_id bigint PRIMARY KEY);

CREATE FUNCTION touch_index() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO index_task VALUES (coalesce(NEW.id, OLD.id), nextval('index_version'))
    ON CONFLICT (document_id) DO UPDATE SET version = excluded.version;
  IF TG_OP = 'DELETE' THEN
    INSERT INTO removed_file VALUES (OLD.id) ON CONFLICT DO NOTHING;
  END IF;
  RETURN NULL;
END $$;
-- Dans la base plutôt que dans le code : aucune modification, même par cascade, ne peut oublier l'index.
CREATE TRIGGER document_changed AFTER DELETE OR UPDATE OF title, body, status, type, day, collection_id ON document
  FOR EACH ROW EXECUTE FUNCTION touch_index();
