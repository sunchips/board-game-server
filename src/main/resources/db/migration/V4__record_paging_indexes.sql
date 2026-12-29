-- Keyset paging walks records by (created_at DESC, id DESC) within a user,
-- optionally within one game. The first index supersedes the V2 one, which has
-- the same leading columns but no id tie-breaker.
CREATE INDEX idx_game_records_user_paging
    ON game_records (user_id, created_at DESC, id DESC);
CREATE INDEX idx_game_records_user_game_paging
    ON game_records (user_id, game, created_at DESC, id DESC);
DROP INDEX idx_game_records_user_id;
