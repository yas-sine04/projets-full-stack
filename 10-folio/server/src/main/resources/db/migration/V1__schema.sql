CREATE EXTENSION IF NOT EXISTS btree_gist;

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

CREATE TABLE book (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name text NOT NULL,
  siren text CHECK (siren ~ '^[0-9]{9}$')
);

CREATE TABLE member (
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  role text NOT NULL CHECK (role IN ('READER', 'EDITOR', 'OWNER')),
  PRIMARY KEY (book_id, account_id)
);
CREATE INDEX member_account ON member (account_id);

CREATE TABLE fiscal_year (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  starts date NOT NULL,
  ends date NOT NULL CHECK (ends > starts),
  closed_at timestamptz,
  -- Dernière écriture validée : son numéro et son empreinte. Cette ligne sert de verrou pour la suite.
  last_number int NOT NULL DEFAULT 0,
  last_hash bytea NOT NULL DEFAULT decode(repeat('00', 32), 'hex'),
  UNIQUE (book_id, id),
  EXCLUDE USING gist (book_id WITH =, daterange(starts, ends, '[]') WITH &&)
);

CREATE TABLE ledger_account (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  number text NOT NULL CHECK (number ~ '^[1-7][0-9]{2,9}$'),
  name text NOT NULL,
  UNIQUE (book_id, number),
  UNIQUE (book_id, id)
);

CREATE TABLE journal (
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  code text NOT NULL,
  name text NOT NULL,
  PRIMARY KEY (book_id, code)
);

CREATE TABLE entry (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  book_id bigint NOT NULL REFERENCES book ON DELETE CASCADE,
  year_id bigint NOT NULL,
  journal text NOT NULL,
  day date NOT NULL,
  piece text NOT NULL,
  label text NOT NULL,
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'POSTED')),
  version int NOT NULL DEFAULT 1,
  number int,
  posted_at timestamptz,
  hash bytea,
  -- Écriture que celle-ci annule : une seule fois au plus.
  reverses bigint UNIQUE REFERENCES entry,
  -- Report des soldes, créé par la clôture de l'exercice précédent.
  opening boolean NOT NULL DEFAULT false,
  created_by bigint REFERENCES account ON DELETE SET NULL,
  -- Choisie par le navigateur : une demande répétée après une coupure ne crée pas de doublon.
  client_key uuid,
  UNIQUE (book_id, id),
  UNIQUE (book_id, client_key),
  UNIQUE (year_id, number),
  FOREIGN KEY (book_id, year_id) REFERENCES fiscal_year (book_id, id) ON DELETE CASCADE,
  FOREIGN KEY (book_id, journal) REFERENCES journal,
  CHECK ((status = 'POSTED') = (number IS NOT NULL AND posted_at IS NOT NULL AND hash IS NOT NULL))
);
CREATE INDEX entry_day ON entry (year_id, day, id);

-- Montants en centimes. book_id est répété pour que la base refuse un compte d'une autre comptabilité.
CREATE TABLE line (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  book_id bigint NOT NULL,
  entry_id bigint NOT NULL,
  position int NOT NULL,
  account_id bigint NOT NULL,
  label text NOT NULL DEFAULT '',
  debit bigint NOT NULL,
  credit bigint NOT NULL,
  -- Lettrage : rapproche une facture et son règlement. Ne modifie pas l'écriture.
  letter text,
  letter_day date,
  UNIQUE (entry_id, position),
  FOREIGN KEY (book_id, entry_id) REFERENCES entry (book_id, id) ON DELETE CASCADE,
  FOREIGN KEY (book_id, account_id) REFERENCES ledger_account (book_id, id),
  CHECK (debit >= 0 AND credit >= 0 AND (debit = 0) <> (credit = 0) AND debit + credit <= 10000000000000)
);
CREATE INDEX line_account ON line (account_id);

-- Lignes de relevé bancaire. amount > 0 : argent reçu.
CREATE TABLE bank_line (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  book_id bigint NOT NULL,
  account_id bigint NOT NULL,
  day date NOT NULL,
  label text NOT NULL,
  amount bigint NOT NULL CHECK (amount <> 0),
  external_id text NOT NULL,
  UNIQUE (account_id, external_id),
  FOREIGN KEY (book_id, account_id) REFERENCES ledger_account (book_id, id) ON DELETE CASCADE
);

CREATE TABLE bank_balance (
  account_id bigint PRIMARY KEY REFERENCES ledger_account ON DELETE CASCADE,
  day date NOT NULL,
  amount bigint NOT NULL
);

-- Une ligne de relevé peut regrouper plusieurs écritures ; une écriture n'est pointée qu'une fois.
CREATE TABLE bank_match (
  line_id bigint PRIMARY KEY REFERENCES line,
  bank_line_id bigint NOT NULL REFERENCES bank_line ON DELETE CASCADE
);
CREATE INDEX bank_match_line ON bank_match (bank_line_id);

-- Règles comptables, tenues par la base elle-même : aucun code, présent ou futur, ne peut les contourner.

CREATE FUNCTION check_entry() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  y fiscal_year;
  total bigint;
  lines int;
BEGIN
  IF TG_OP <> 'INSERT' AND OLD.status = 'POSTED' THEN
    RAISE EXCEPTION 'écriture validée : ni modification ni suppression';
  END IF;
  IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
  IF TG_OP = 'INSERT' AND NEW.status = 'POSTED' THEN
    RAISE EXCEPTION 'une écriture naît en brouillon';
  END IF;
  SELECT * INTO y FROM fiscal_year WHERE id = NEW.year_id FOR SHARE;
  IF y.closed_at IS NOT NULL THEN RAISE EXCEPTION 'exercice clos'; END IF;
  IF NEW.day NOT BETWEEN y.starts AND y.ends THEN RAISE EXCEPTION 'date hors de l''exercice'; END IF;
  IF NEW.status = 'POSTED' THEN
    SELECT coalesce(sum(debit - credit), 0), count(*) INTO total, lines FROM line WHERE entry_id = NEW.id;
    IF total <> 0 OR lines < 2 THEN RAISE EXCEPTION 'écriture non équilibrée'; END IF;
    IF NEW.number <> y.last_number + 1 THEN RAISE EXCEPTION 'numéro hors séquence'; END IF;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER entry_rules BEFORE INSERT OR UPDATE OR DELETE ON entry FOR EACH ROW EXECUTE FUNCTION check_entry();

CREATE FUNCTION check_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  state text;
BEGIN
  IF TG_OP = 'UPDATE' AND to_jsonb(NEW) - 'letter' - 'letter_day' = to_jsonb(OLD) - 'letter' - 'letter_day' THEN
    RETURN NEW;
  END IF;
  -- Verrou : une ligne ne peut pas s'ajouter pendant que l'écriture est en train d'être validée.
  SELECT status INTO state FROM entry WHERE id = CASE TG_OP WHEN 'INSERT' THEN NEW.entry_id ELSE OLD.entry_id END FOR SHARE;
  IF state = 'POSTED' OR TG_OP = 'UPDATE' AND NEW.entry_id <> OLD.entry_id THEN
    RAISE EXCEPTION 'écriture validée : ni modification ni suppression';
  END IF;
  RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
END $$;
CREATE TRIGGER line_rules BEFORE INSERT OR UPDATE OR DELETE ON line FOR EACH ROW EXECUTE FUNCTION check_line();

CREATE FUNCTION check_year() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.closed_at IS NOT NULL THEN RAISE EXCEPTION 'exercice clos'; END IF;
  IF (NEW.starts, NEW.ends, NEW.book_id) <> (OLD.starts, OLD.ends, OLD.book_id) THEN RAISE EXCEPTION 'dates figées'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER year_rules BEFORE UPDATE ON fiscal_year FOR EACH ROW EXECUTE FUNCTION check_year();

CREATE FUNCTION check_number() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'le numéro d''un compte est figé';
END $$;
CREATE TRIGGER account_number BEFORE UPDATE OF number, book_id ON ledger_account
  FOR EACH ROW WHEN (NEW.number <> OLD.number OR NEW.book_id <> OLD.book_id) EXECUTE FUNCTION check_number();
