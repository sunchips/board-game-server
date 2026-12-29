-- Client-generated id of the create request. A client that never saw the
-- response repeats the request with the same key and gets the original record.
-- Null for clients that don't send one.
ALTER TABLE game_records ADD COLUMN idempotency_key UUID;
CREATE UNIQUE INDEX idx_game_records_user_idempotency_key
    ON game_records (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;
