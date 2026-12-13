-- What the load test sends to: a source, and a connection from it to the sink.
--
-- The rows are written here because Postfly has no API yet to create them through. A source
-- with a signing secret cannot be made this way, since the secret is stored encrypted. So this
-- source takes every request without a signature.
--
-- Variables: deliver (true or false) and at_once (the requests that may be under way to the
-- sink at the same time). run.sh sets both.

-- A repeated webhook is recognized by its X-Event-Id header. Every webhook of the test has
-- another id, so each one is stored after a look into the index that finds duplicates.
INSERT INTO sources (slug, name, verifier, dedupe_mode, dedupe_header)
VALUES ('loadtest', 'Load test', 'none', 'header', 'X-Event-Id');

\if :deliver
INSERT INTO destinations (name, url, max_concurrency)
VALUES ('Sink', 'http://sink:8080/hooks', :at_once);

-- An empty retry policy is the policy that a connection starts with.
INSERT INTO connections (source_id, destination_id, name, retry_policy)
SELECT s.id, d.id, 'Load test to sink', '{}'::jsonb
FROM sources s, destinations d;
\endif
