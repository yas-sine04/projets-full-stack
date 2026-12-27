CREATE EXTENSION IF NOT EXISTS unaccent;
CREATE EXTENSION IF NOT EXISTS btree_gin;

-- Rôle sous lequel l'application travaille. Un rôle est commun à tout le serveur PostgreSQL : il peut déjà exister.
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'guichet_app') THEN
    CREATE ROLE guichet_app NOLOGIN;
  END IF;
EXCEPTION WHEN duplicate_object OR unique_violation THEN NULL; -- créé au même instant par une autre migration
END $$;
DO $$ BEGIN
  IF NOT pg_has_role('guichet_app', 'SET') THEN
    EXECUTE format('GRANT guichet_app TO %I', current_user);
  END IF;
END $$;

-- Organisation au nom de laquelle la transaction s'exécute ; NULL si elle n'a pas été annoncée.
CREATE FUNCTION current_org() RETURNS bigint LANGUAGE sql STABLE
  RETURN nullif(current_setting('app.org_id', true), '')::bigint;

-- unaccent() n'est pas déclarée immuable, car son dictionnaire peut changer. Le nôtre est fixé.
CREATE FUNCTION search_vector(body text) RETURNS tsvector LANGUAGE sql IMMUTABLE PARALLEL SAFE
  AS $$ SELECT to_tsvector('french'::regconfig, public.unaccent('public.unaccent'::regdictionary, body)) $$;

CREATE SEQUENCE organisation_id;
CREATE TABLE organisation (
  id          bigint PRIMARY KEY,
  name        text NOT NULL,
  slug        text NOT NULL UNIQUE,
  zone        text NOT NULL,
  next_ticket integer NOT NULL DEFAULT 1
);

-- Heures d'ouverture, en minutes depuis minuit. Un jour absent est fermé.
CREATE TABLE opening (
  org_id  bigint NOT NULL REFERENCES organisation,
  day     smallint NOT NULL CHECK (day BETWEEN 1 AND 7),
  opens   smallint NOT NULL CHECK (opens >= 0),
  closes  smallint NOT NULL CHECK (closes <= 1440 AND closes > opens),
  PRIMARY KEY (org_id, day)
);
CREATE TABLE holiday (
  org_id bigint NOT NULL REFERENCES organisation,
  day    date NOT NULL,
  PRIMARY KEY (org_id, day)
);
CREATE TABLE target (
  org_id           bigint NOT NULL REFERENCES organisation,
  priority         text NOT NULL CHECK (priority IN ('LOW', 'NORMAL', 'HIGH', 'URGENT')),
  response_minutes   integer NOT NULL CHECK (response_minutes > 0),
  resolution_minutes integer NOT NULL CHECK (resolution_minutes > 0),
  PRIMARY KEY (org_id, priority)
);

CREATE TABLE agent (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  org_id        bigint NOT NULL REFERENCES organisation,
  email         text NOT NULL,
  name          text NOT NULL,
  password_hash text NOT NULL,
  admin         boolean NOT NULL,
  active        boolean NOT NULL DEFAULT true,
  UNIQUE (org_id, id)
);
CREATE UNIQUE INDEX agent_email_unique ON agent (lower(email));

CREATE TABLE invitation (
  token_hash bytea PRIMARY KEY,
  org_id     bigint NOT NULL REFERENCES organisation,
  admin      boolean NOT NULL,
  expires_at timestamptz NOT NULL
);

CREATE TABLE ticket (
  id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  org_id            bigint NOT NULL REFERENCES organisation,
  number            integer NOT NULL,
  token_hash        bytea NOT NULL UNIQUE,
  requester_name    text NOT NULL,
  requester_email   text NOT NULL,
  subject           text NOT NULL,
  status            text NOT NULL CHECK (status IN ('OPEN', 'WAITING', 'SOLVED')),
  priority          text NOT NULL,
  assignee_id       bigint,
  version           integer NOT NULL DEFAULT 0,
  created_at        timestamptz NOT NULL,
  updated_at        timestamptz NOT NULL,
  response_due_at   timestamptz NOT NULL,
  responded_at      timestamptz,
  -- Le délai de résolution ne court que lorsque la demande est à traiter. used_seconds est le temps ouvré déjà
  -- consommé avant running_since ; running_since et resolution_due_at sont nuls pendant une pause.
  used_seconds      bigint NOT NULL DEFAULT 0,
  running_since     timestamptz,
  resolution_due_at timestamptz,
  search            tsvector GENERATED ALWAYS AS (search_vector(subject || ' ' || requester_name || ' ' || requester_email)) STORED,
  UNIQUE (org_id, number),
  UNIQUE (org_id, id),
  -- Clé composée : même par erreur, un agent ne peut pas être celui d'une autre organisation. Les clés étrangères
  -- simples sont vérifiées sans tenir compte de l'isolation.
  FOREIGN KEY (org_id, assignee_id) REFERENCES agent (org_id, id),
  FOREIGN KEY (org_id, priority) REFERENCES target (org_id, priority),
  CHECK ((status = 'OPEN') = (running_since IS NOT NULL)),
  CHECK ((status = 'OPEN') = (resolution_due_at IS NOT NULL))
);
CREATE INDEX ticket_by_status ON ticket (org_id, status);
CREATE INDEX ticket_search ON ticket USING gin (org_id, search);

CREATE TABLE entry (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  org_id     bigint NOT NULL,
  ticket_id  bigint NOT NULL,
  -- REQUEST : du demandeur. REPLY : réponse publique. NOTE et EVENT : visibles de l'équipe seulement.
  kind       text NOT NULL CHECK (kind IN ('REQUEST', 'REPLY', 'NOTE', 'EVENT')),
  author     text NOT NULL,
  body       text NOT NULL,
  created_at timestamptz NOT NULL,
  search     tsvector GENERATED ALWAYS AS (search_vector(body)) STORED,
  FOREIGN KEY (org_id, ticket_id) REFERENCES ticket (org_id, id)
);
CREATE INDEX entry_by_ticket ON entry (ticket_id, id);
CREATE INDEX entry_search ON entry USING gin (org_id, search) WHERE kind <> 'EVENT';

-- Isolation : chaque table d'organisation ne montre et n'accepte que les lignes de l'organisation annoncée.
-- Sans annonce, current_org() est NULL et tout est invisible.
ALTER TABLE organisation ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_organisation ON organisation USING (id = current_org());
DO $$ DECLARE name text; BEGIN
  FOREACH name IN ARRAY ARRAY['opening', 'holiday', 'target', 'agent', 'invitation', 'ticket', 'entry'] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', name);
    EXECUTE format('CREATE POLICY own_organisation ON %I USING (org_id = current_org())', name);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON organisation, opening, holiday, target, agent, invitation, ticket, entry TO guichet_app;
GRANT DELETE ON opening, holiday, invitation TO guichet_app;
GRANT USAGE ON SEQUENCE organisation_id TO guichet_app;

-- Les seules questions permises avant de connaître l'organisation. Chacune exige de détenir la bonne clé.
CREATE FUNCTION find_login(p_email text) RETURNS TABLE (id bigint, org_id bigint, email text, name text, password_hash text, admin boolean)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp
  AS $$ SELECT a.id, a.org_id, a.email, a.name, a.password_hash, a.admin FROM agent a WHERE lower(a.email) = lower(p_email) AND a.active $$;
CREATE FUNCTION find_organisation(p_slug text) RETURNS bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp
  AS $$ SELECT o.id FROM organisation o WHERE o.slug = p_slug $$;
CREATE FUNCTION find_ticket(p_token_hash bytea) RETURNS TABLE (org_id bigint, id bigint)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp
  AS $$ SELECT t.org_id, t.id FROM ticket t WHERE t.token_hash = p_token_hash $$;
CREATE FUNCTION find_invitation(p_token_hash bytea) RETURNS bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp
  AS $$ SELECT i.org_id FROM invitation i WHERE i.token_hash = p_token_hash $$;

-- Demandes de l'organisation annoncée dont le sujet, le demandeur ou un message correspond. Derrière une politique
-- d'isolation, PostgreSQL refuse d'utiliser un index pour l'opérateur @@ (il n'est pas « leakproof ») et relirait
-- tous les messages. Cette fonction contourne donc la politique, et applique elle-même le filtre d'organisation.
CREATE FUNCTION search_tickets(words text) RETURNS SETOF bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp
  AS $$
    SELECT t.id FROM ticket t WHERE t.org_id = current_org() AND t.search @@ websearch_to_tsquery('french', unaccent(words))
    UNION
    SELECT e.ticket_id FROM entry e WHERE e.org_id = current_org() AND e.kind <> 'EVENT' AND e.search @@ websearch_to_tsquery('french', unaccent(words))
  $$;
REVOKE ALL ON FUNCTION find_login, find_organisation, find_ticket, find_invitation, search_tickets FROM PUBLIC;
GRANT EXECUTE ON FUNCTION find_login, find_organisation, find_ticket, find_invitation, search_tickets TO guichet_app;

-- Tables de Spring Session.
CREATE TABLE spring_session (
  primary_id            char(36) NOT NULL PRIMARY KEY,
  session_id            char(36) NOT NULL UNIQUE,
  creation_time         bigint NOT NULL,
  last_access_time      bigint NOT NULL,
  max_inactive_interval int NOT NULL,
  expiry_time           bigint NOT NULL,
  principal_name        varchar(100)
);
CREATE INDEX spring_session_expiry ON spring_session (expiry_time);
CREATE INDEX spring_session_principal ON spring_session (principal_name);
CREATE TABLE spring_session_attributes (
  session_primary_id char(36) NOT NULL REFERENCES spring_session (primary_id) ON DELETE CASCADE,
  attribute_name     varchar(200) NOT NULL,
  attribute_bytes    bytea NOT NULL,
  PRIMARY KEY (session_primary_id, attribute_name)
);
GRANT SELECT, INSERT, UPDATE, DELETE ON spring_session, spring_session_attributes TO guichet_app;
