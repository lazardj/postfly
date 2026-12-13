-- What the database knows after a run of the load test. run.sh prints it.

SELECT 'Events stored: ' || count(*) FROM events;

SELECT 'Deliveries ' || lower(state) || ': ' || count(*)
FROM deliveries
GROUP BY state
ORDER BY state;

-- From the arrival of the first webhook to the end of the last delivery.
SELECT 'Delivered in a second: '
       || round(count(*) / greatest(extract(epoch FROM max(d.updated_at) - min(e.received_at)), 1))
FROM deliveries d
JOIN events e ON e.id = d.event_id
WHERE d.state = 'SUCCEEDED'
HAVING count(*) > 0;

-- How long an event took from its arrival until its destination had answered.
WITH waits AS (
  SELECT extract(epoch FROM d.updated_at - e.received_at) AS seconds
  FROM deliveries d
  JOIN events e ON e.id = d.event_id
  WHERE d.state = 'SUCCEEDED'
)
SELECT 'From received to delivered, in seconds: median '
       || round(percentile_cont(0.5) WITHIN GROUP (ORDER BY seconds)::numeric, 3)
       || ', 99th percentile '
       || round(percentile_cont(0.99) WITHIN GROUP (ORDER BY seconds)::numeric, 3)
       || ', longest '
       || round(max(seconds)::numeric, 3)
FROM waits
HAVING count(*) > 0;

-- The requests to the sink themselves.
SELECT 'Attempts: ' || count(*)
       || ', of which answered with 204: ' || count(*) FILTER (WHERE status_code = 204)
       || '. One attempt in milliseconds: median '
       || round(percentile_cont(0.5) WITHIN GROUP (ORDER BY duration_ms))
       || ', 99th percentile '
       || round(percentile_cont(0.99) WITHIN GROUP (ORDER BY duration_ms))
FROM delivery_attempts
HAVING count(*) > 0;
