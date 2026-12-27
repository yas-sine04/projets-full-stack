CREATE TABLE account (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  username      text NOT NULL UNIQUE CHECK (username ~ '^[a-z0-9]([a-z0-9-]{0,37}[a-z0-9])?$'),
  email         text NOT NULL,
  name          text NOT NULL,
  password_hash text NOT NULL,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX account_email ON account (lower(email));

CREATE TABLE session (
  token_hash bytea PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);

-- Jetons pour git et pour l'API. Seule l'empreinte est gardée.
CREATE TABLE access_token (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  name       text NOT NULL,
  token_hash bytea NOT NULL UNIQUE,
  can_write  boolean NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  used_at    timestamptz
);

CREATE TABLE repository (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id       bigint NOT NULL REFERENCES account,
  name           text NOT NULL CHECK (name ~ '^[a-z0-9_][a-z0-9._-]{0,59}$' AND name !~ '\.git$'),
  description    text NOT NULL DEFAULT '',
  private        boolean NOT NULL,
  default_branch text NOT NULL DEFAULT 'main',
  -- Tickets et demandes de fusion partagent la même numérotation.
  last_number    int NOT NULL DEFAULT 0,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  UNIQUE (owner_id, name)
);

-- Dépôts supprimés dont le dossier reste à effacer. Un dossier inconnu mais absent d'ici n'est jamais touché : il peut
-- s'agir d'un serveur relancé par erreur avec une autre base.
CREATE TABLE removed_repository (id bigint PRIMARY KEY);

CREATE TABLE member (
  repo_id    bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  role       text NOT NULL CHECK (role IN ('READ', 'WRITE', 'ADMIN')),
  PRIMARY KEY (repo_id, account_id)
);
CREATE INDEX member_account ON member (account_id);

CREATE TABLE protection (
  repo_id    bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  branch     text NOT NULL,
  approvals  int NOT NULL CHECK (approvals BETWEEN 0 AND 10),
  require_ci boolean NOT NULL,
  PRIMARY KEY (repo_id, branch)
);

-- Dernier état des branches et étiquettes dont les conséquences ont été traitées. Comparé au dépôt Git, qui fait foi.
CREATE TABLE known_ref (
  repo_id bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  name    text NOT NULL,
  sha     text NOT NULL,
  PRIMARY KEY (repo_id, name)
);

CREATE TABLE ticket (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  repo_id    bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  number     int NOT NULL,
  is_pull    boolean NOT NULL,
  title      text NOT NULL,
  body       text NOT NULL,
  author_id  bigint NOT NULL REFERENCES account,
  state      text NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN', 'CLOSED', 'MERGED')),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  search     tsvector GENERATED ALWAYS AS (to_tsvector('french', title || ' ' || body)) STORED,
  UNIQUE (repo_id, number),
  CHECK (is_pull OR state <> 'MERGED')
);
CREATE INDEX ticket_list ON ticket (repo_id, is_pull, state, number DESC);
CREATE INDEX ticket_search ON ticket USING gin (search);

CREATE TABLE pull (
  ticket_id bigint PRIMARY KEY REFERENCES ticket ON DELETE CASCADE,
  source    text NOT NULL,
  target    text NOT NULL,
  head_sha  text NOT NULL,
  -- Point de départ retenu au moment de la fusion : le contenu relu reste affichable ensuite.
  base_sha  text,
  -- Commit de fusion préparé. Écrit avant de déplacer la branche, pour reconnaître la fusion même après un arrêt brutal.
  merge_sha text,
  merged_by bigint REFERENCES account
);
CREATE INDEX pull_head ON pull (head_sha);

CREATE TABLE label (
  id      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  repo_id bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  name    text NOT NULL,
  tone    int NOT NULL CHECK (tone BETWEEN 0 AND 6),
  UNIQUE (repo_id, name)
);
CREATE TABLE ticket_label (
  ticket_id bigint NOT NULL REFERENCES ticket ON DELETE CASCADE,
  label_id  bigint NOT NULL REFERENCES label ON DELETE CASCADE,
  PRIMARY KEY (ticket_id, label_id)
);
CREATE TABLE assignee (
  ticket_id  bigint NOT NULL REFERENCES ticket ON DELETE CASCADE,
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  PRIMARY KEY (ticket_id, account_id)
);

-- Fil d'un ticket : commentaires, avis et événements.
CREATE TABLE entry (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ticket_id  bigint NOT NULL REFERENCES ticket ON DELETE CASCADE,
  author_id  bigint REFERENCES account,
  kind       text NOT NULL CHECK (kind IN ('COMMENT', 'APPROVE', 'REQUEST_CHANGES', 'CLOSE', 'REOPEN', 'PUSH', 'MERGE')),
  body       text NOT NULL DEFAULT '',
  sha        text,
  created_at timestamptz NOT NULL DEFAULT now(),
  edited_at  timestamptz
);
CREATE INDEX entry_ticket ON entry (ticket_id, id);

-- Discussion accrochée à une ligne. sha est le commit où la ligne a été commentée ; sa position actuelle en est déduite.
CREATE TABLE thread (
  id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ticket_id bigint NOT NULL REFERENCES ticket ON DELETE CASCADE,
  path      text NOT NULL,
  old_side  boolean NOT NULL,
  line      int NOT NULL,
  sha       text NOT NULL,
  excerpt   text NOT NULL,
  resolved  boolean NOT NULL DEFAULT false
);
CREATE INDEX thread_ticket ON thread (ticket_id);
CREATE TABLE thread_comment (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  thread_id  bigint NOT NULL REFERENCES thread ON DELETE CASCADE,
  author_id  bigint NOT NULL REFERENCES account,
  body       text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX thread_comment_thread ON thread_comment (thread_id, id);

CREATE TABLE notification (
  account_id bigint NOT NULL REFERENCES account ON DELETE CASCADE,
  ticket_id  bigint NOT NULL REFERENCES ticket ON DELETE CASCADE,
  summary    text NOT NULL,
  unread     boolean NOT NULL DEFAULT true,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (account_id, ticket_id)
);

CREATE TABLE runner (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  -- Sans dépôt : exécuteur commun à tous.
  repo_id    bigint REFERENCES repository ON DELETE CASCADE,
  name       text NOT NULL,
  token_hash bytea NOT NULL UNIQUE,
  seen_at    timestamptz
);

CREATE TABLE pipeline (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  repo_id     bigint NOT NULL REFERENCES repository ON DELETE CASCADE,
  ref         text NOT NULL,
  sha         text NOT NULL,
  title       text NOT NULL,
  author_id   bigint REFERENCES account,
  status      text NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED', 'CANCELED')),
  error       text,
  created_at  timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz
);
CREATE INDEX pipeline_repo ON pipeline (repo_id, id DESC);
CREATE INDEX pipeline_sha ON pipeline (repo_id, sha);
CREATE INDEX pipeline_active ON pipeline (id) WHERE status IN ('PENDING', 'RUNNING');

CREATE TABLE job (
  id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  pipeline_id     bigint NOT NULL REFERENCES pipeline ON DELETE CASCADE,
  name            text NOT NULL,
  image           text NOT NULL,
  script          text NOT NULL,
  needs           text[] NOT NULL,
  timeout_minutes int NOT NULL,
  status          text NOT NULL CHECK (status IN ('WAITING', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'CANCELED', 'SKIPPED')),
  detail          text,
  attempt         int NOT NULL DEFAULT 0,
  runner_id       bigint REFERENCES runner ON DELETE SET NULL,
  -- Preuve que l'exécuteur est bien celui à qui le travail est confié actuellement.
  claim_hash      bytea,
  lease_until     timestamptz,
  started_at      timestamptz,
  finished_at     timestamptz,
  log_size        int NOT NULL DEFAULT 0,
  UNIQUE (pipeline_id, name)
);
CREATE INDEX job_ready ON job (id) WHERE status = 'READY';
CREATE INDEX job_running ON job (lease_until) WHERE status = 'RUNNING';
CREATE TABLE job_log (
  job_id   bigint NOT NULL REFERENCES job ON DELETE CASCADE,
  position int NOT NULL,
  content  text NOT NULL,
  PRIMARY KEY (job_id, position)
);
