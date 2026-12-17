-- Postfly initial schema. Needs PostgreSQL 18 or newer for the built-in uuidv7().

-- What an instance keeps about itself, one row for each thing.
--
-- encryption_key_check: the HMAC-SHA256 of a fixed text with the encryption key, in hex. It is
-- not the key and cannot be turned back into it. Postfly holds its key against it at every
-- start and does not start with another one, which could read none of the secrets stored here.
CREATE TABLE instance_settings (
  name  text PRIMARY KEY,
  value text NOT NULL
);

CREATE TABLE users (
  id            uuid PRIMARY KEY DEFAULT uuidv7(),
  email         text UNIQUE NOT NULL,
  password_hash text NOT NULL,
  role          text NOT NULL DEFAULT 'admin',
  created_at    timestamptz NOT NULL DEFAULT now()
);

-- A sign-in in a browser. It ends when the user signs out, when it runs out, or when the
-- password of the user is reset.
CREATE TABLE sessions (
  id           uuid PRIMARY KEY DEFAULT uuidv7(),
  user_id      uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  -- The SHA-256 hash of the token in the session cookie, in hex. The token itself is only in
  -- the browser, so a copy of this table signs nobody in.
  token_hash   text UNIQUE NOT NULL,
  created_at   timestamptz NOT NULL,
  -- Moved forward while the session is in use, about once a minute.
  last_seen_at timestamptz NOT NULL,
  -- The session ends at this time even when it is in use.
  expires_at   timestamptz NOT NULL
);

-- A sign-in that failed, or one whose password is being checked right now. Postfly counts
-- them to stop someone who tries one password after another. A row goes when its sign-in
-- succeeds, and when it is older than the time that Postfly counts over.
CREATE TABLE sign_in_attempts (
  id           uuid PRIMARY KEY DEFAULT uuidv7(),
  -- Where the request came from: an IPv4 address, or the /64 network of an IPv6 address.
  address      text NOT NULL,
  -- The SHA-256 hash of the email address that was tried, in hex. People type other things
  -- into that field by mistake, a password for one, so the text itself is not kept.
  email_hash   text NOT NULL,
  attempted_at timestamptz NOT NULL
);

CREATE INDEX sign_in_attempts_address ON sign_in_attempts (address, attempted_at);
CREATE INDEX sign_in_attempts_email ON sign_in_attempts (email_hash, attempted_at);
CREATE INDEX sign_in_attempts_time ON sign_in_attempts (attempted_at);

-- A key that a program sends to use the API (Authorization: Bearer pf_...).
CREATE TABLE api_keys (
  id           uuid PRIMARY KEY DEFAULT uuidv7(),
  name         text NOT NULL,
  -- The first characters of the key, shown in the UI to tell keys apart, for example
  -- "pf_ab12cd34".
  prefix       text NOT NULL,
  -- The SHA-256 hash of the full key, in hex. The full key is shown once, when it is created,
  -- so a copy of this table lets nobody in.
  key_hash     text UNIQUE NOT NULL,
  -- Who created the key. Empty once that user is gone: the key goes on working.
  created_by   uuid REFERENCES users(id) ON DELETE SET NULL,
  -- Moved forward while the key is in use, about once a minute.
  last_used_at timestamptz,
  -- Set when the key is revoked. It lets nobody in from then on, and it stays in the list.
  revoked_at   timestamptz,
  created_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sources (
  id              uuid PRIMARY KEY DEFAULT uuidv7(),
  -- [a-z0-9-]{3,64}, random by default. The inbound URL is /in/{slug}.
  slug            text UNIQUE NOT NULL,
  name            text NOT NULL,
  -- 'none' | 'hmac' | 'github' | 'stripe' (more later)
  verifier        text NOT NULL,
  -- Non-secret verifier options: header name, encoding, tolerance.
  verifier_config jsonb NOT NULL DEFAULT '{}'::jsonb,
  -- The encrypted signing secret.
  secret_enc      bytea,
  -- 'provider_id' | 'body_hash' | 'header' | 'none'
  dedupe_mode     text NOT NULL DEFAULT 'provider_id',
  -- Used when dedupe_mode = 'header'.
  dedupe_header   text,
  enabled         boolean NOT NULL DEFAULT true,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE destinations (
  id                 uuid PRIMARY KEY DEFAULT uuidv7(),
  name               text NOT NULL,
  url                text NOT NULL,
  -- An encrypted JSON object of static headers.
  headers_enc        bytea,
  -- Optional. When set, Postfly signs outbound requests with it. Encrypted.
  signing_secret_enc bytea,
  timeout_ms         int NOT NULL DEFAULT 10000,
  max_concurrency    int NOT NULL DEFAULT 5,
  paused             boolean NOT NULL DEFAULT false,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE connections (
  id             uuid PRIMARY KEY DEFAULT uuidv7(),
  source_id      uuid NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
  destination_id uuid NOT NULL REFERENCES destinations(id) ON DELETE RESTRICT,
  name           text,
  -- null = match every event.
  filter_rules   jsonb,
  retry_policy   jsonb NOT NULL,
  enabled        boolean NOT NULL DEFAULT true,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX connections_source ON connections (source_id) WHERE enabled;

CREATE TABLE events (
  id           uuid PRIMARY KEY DEFAULT uuidv7(),
  source_id    uuid NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
  dedupe_key   text,
  method       text NOT NULL,
  path         text NOT NULL,
  query        text,
  -- An array of [name, value] pairs, in the original order and case.
  headers      jsonb NOT NULL,
  -- The exact raw bytes that were received.
  body         bytea NOT NULL,
  content_type text,
  verified     boolean NOT NULL,
  received_at  timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX events_dedupe ON events (source_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE INDEX events_source_time ON events (source_id, received_at DESC);
CREATE INDEX events_time ON events (received_at DESC);

CREATE TABLE deliveries (
  id              uuid PRIMARY KEY DEFAULT uuidv7(),
  event_id        uuid NOT NULL REFERENCES events(id) ON DELETE CASCADE,
  connection_id   uuid NOT NULL REFERENCES connections(id) ON DELETE CASCADE,
  -- Copied from the connection, so the worker can enforce per-destination limits and skip
  -- paused destinations without joining through connections.
  destination_id  uuid NOT NULL REFERENCES destinations(id) ON DELETE CASCADE,
  -- PENDING | IN_FLIGHT | RETRYING | SUCCEEDED | FAILED | FILTERED
  state           text NOT NULL,
  -- ingest | replay | manual_retry
  origin          text NOT NULL DEFAULT 'ingest',
  replay_of       uuid REFERENCES deliveries(id) ON DELETE SET NULL,
  attempt_count   int NOT NULL DEFAULT 0,
  next_attempt_at timestamptz,
  locked_until    timestamptz,
  last_status     int,
  last_error      text,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now()
);
-- The queue. The worker takes the longest due deliveries of each destination, as many as the
-- destination has room for, so the destination comes first.
CREATE INDEX deliveries_due ON deliveries (destination_id, next_attempt_at)
  WHERE state IN ('PENDING','RETRYING');
CREATE INDEX deliveries_inflight ON deliveries (locked_until) WHERE state = 'IN_FLIGHT';
CREATE INDEX deliveries_event ON deliveries (event_id);
CREATE INDEX deliveries_failed ON deliveries (destination_id, updated_at DESC)
  WHERE state = 'FAILED';
-- Deleting a delivery makes PostgreSQL look for deliveries that are replays of it, to clear
-- their replay_of. Without this index that is a full table scan for every deleted row, which
-- would make the retention purge slower as the table grows.
CREATE INDEX deliveries_replay_of ON deliveries (replay_of) WHERE replay_of IS NOT NULL;
-- A failed delivery is retried by hand once. If the retry fails too, the retry is what is
-- retried next. The database holds this, so that two requests at the same moment cannot both
-- send a delivery again.
CREATE UNIQUE INDEX deliveries_retry_of ON deliveries (replay_of)
  WHERE origin = 'manual_retry';

CREATE TABLE delivery_attempts (
  id               uuid PRIMARY KEY DEFAULT uuidv7(),
  delivery_id      uuid NOT NULL REFERENCES deliveries(id) ON DELETE CASCADE,
  attempt_number   int NOT NULL,
  attempted_at     timestamptz NOT NULL DEFAULT now(),
  status_code      int,
  duration_ms      int,
  response_headers jsonb,
  -- The first 2 KB of the response body.
  response_snippet text,
  -- Timeout, connection refused, SSRF blocked and so on.
  error            text
);
CREATE INDEX attempts_delivery ON delivery_attempts (delivery_id, attempt_number);
