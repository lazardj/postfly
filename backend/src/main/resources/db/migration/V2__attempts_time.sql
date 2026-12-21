-- The dashboard counts the attempts of a period by what they came to: an answer with a 2xx status,
-- an answer with another one, or none. It finds them by their time, and the status in the index
-- spares it the rows themselves, so that it costs by what was tried in the period.
CREATE INDEX attempts_time ON delivery_attempts (attempted_at) INCLUDE (status_code);
