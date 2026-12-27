CREATE TABLE account (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email         text NOT NULL,
  name          text NOT NULL,
  password_hash text NOT NULL,
  admin         boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX account_email_unique ON account (lower(email));

CREATE TABLE product (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name        text NOT NULL,
  category    text NOT NULL,
  description text NOT NULL,
  price_cents bigint NOT NULL CHECK (price_cents > 0),
  -- Quantité encore disponible à la vente, réservations déduites. La contrainte interdit toute survente.
  stock       integer NOT NULL CONSTRAINT product_stock_positive CHECK (stock >= 0),
  active      boolean NOT NULL,
  version     bigint NOT NULL
);
CREATE UNIQUE INDEX product_name_unique ON product (lower(name));

CREATE TABLE customer_order (
  id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id      bigint NOT NULL REFERENCES account,
  idempotency_key uuid NOT NULL,
  status          text NOT NULL CHECK (status IN ('PENDING', 'PAID', 'SHIPPED', 'CANCELLED', 'EXPIRED')),
  total_cents     bigint NOT NULL CHECK (total_cents > 0),
  created_at      timestamptz NOT NULL,
  expires_at      timestamptz NOT NULL,
  CONSTRAINT order_idempotency UNIQUE (account_id, idempotency_key)
);
CREATE INDEX order_to_expire ON customer_order (expires_at) WHERE status = 'PENDING';
CREATE INDEX order_by_status ON customer_order (status, id DESC);

-- Nom et prix sont copiés : une commande passée ne change pas avec le catalogue.
CREATE TABLE order_line (
  order_id         bigint NOT NULL REFERENCES customer_order,
  product_id       bigint NOT NULL REFERENCES product,
  product_name     text NOT NULL,
  unit_price_cents bigint NOT NULL,
  quantity         integer NOT NULL CHECK (quantity > 0),
  PRIMARY KEY (order_id, product_id)
);

CREATE TABLE payment (
  id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  order_id     bigint NOT NULL UNIQUE REFERENCES customer_order,
  reference    uuid NOT NULL UNIQUE,
  amount_cents bigint NOT NULL,
  status       text NOT NULL CHECK (status IN ('WAITING', 'FAILED', 'SUCCEEDED', 'REFUND_DUE'))
);

-- Événements déjà traités : le prestataire peut livrer plusieurs fois le même.
CREATE TABLE payment_event (
  id          text PRIMARY KEY,
  received_at timestamptz NOT NULL DEFAULT now()
);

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
