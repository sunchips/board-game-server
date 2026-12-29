<p align="center"><img src="icon.png" width="160" alt="Board Game"></p>

# board-game-server

Kotlin + Spring Boot service that stores board-game session records and exposes a small REST API for the [iOS app](https://github.com/sunchips/board-game-app-ios). Records are validated at ingest against the JSON Schemas in the sibling [`board-game-record`](../board-game-record/) repo (core + per-game base + any variants), and the game list the app shows comes from the same schemas.

## Stack

- Java 25 toolchain (bytecode targets JVM 24 — Kotlin 2.2.0 doesn't expose a `JVM_25` constant yet; Java 25 runs JVM 24 bytecode without issue)
- Kotlin 2.2, Spring Boot 4.0.5, Gradle Kotlin DSL
- PostgreSQL 18.3 (JSONB columns for flexible player end-states)
- Flyway for schema migrations (via the per-subsystem `spring-boot-flyway` module)
- `com.networknt:json-schema-validator` for Draft 2020-12 validation (Jackson 2) — alongside Spring Boot 4's Jackson 3 on the HTTP layer
- Docker Compose for both local dev and production-style runs

## Layout

```
src/main/kotlin/com/sanchitb/boardgame/
├── BoardGameServerApplication.kt
├── api/             # controllers + DTOs
├── auth/            # Apple token check, session JWTs, prod secret policy
├── config/          # Jackson, JWT filter registration
├── domain/          # JPA entities: users, players, game_records
├── repo/            # Spring Data repositories
├── service/         # game catalog, schema validation, records, paging, stats
└── error/           # ApiError, exception handler
src/main/resources/db/migration/   # Flyway migrations
scripts/                           # deploy, CI gate, webhook, backup, restore test
systemd/  deploy/                  # units, timers and the nginx vhost
```

Schemas are copied at build time from `../board-game-record/` via the `copyBoardGameSchemas` Gradle task. The server assumes that sibling repo is checked out alongside this one.

## Configuration

All settings are env-overridable. Defaults are for a dev postgres on localhost.

| Variable | Default | Notes |
|----------|---------|-------|
| `SERVER_PORT` | `8080` | HTTP port. |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/boardgame` | JDBC URL. |
| `DATABASE_USER` | `boardgame` | |
| `DATABASE_PASSWORD` | `boardgame` | |
| `SPRING_PROFILES_ACTIVE` | `default` | `prod` tightens logging and refuses to start without a real JWT secret. |
| `APPLE_BUNDLE_ID` | `com.sanchitb.boardgamerecorder` | `aud` claim the server requires on Apple ID tokens. Must be the iOS bundle id. |
| `BOARD_GAME_JWT_SECRET` | `dev-only-secret…` | HMAC signing key for session JWTs. **Mandatory in prod**, see below. |
| `BOARD_GAME_JWT_TTL_HOURS` | `720` | Session token lifetime (default 30 days). |
| `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY` | unset | Optional; revoke Sign in with Apple tokens on account deletion. |

With the `prod` profile the server stops at startup if `BOARD_GAME_JWT_SECRET` is missing, still the public development default, or shorter than 32 bytes. Generate one with `openssl rand -base64 48`. Changing it signs everybody out.

## Authentication

Every `/api/*` route except `/api/auth/**` requires a session JWT in the `Authorization: Bearer <token>` header (401 otherwise). Clients get one by exchanging an Apple ID token:

```
POST /api/auth/apple
{ "identity_token": "<eyJraWQi…>", "full_name": "Alex Example" }
→ 200 { "token": "eyJ0eXAi…", "expires_at": "…", "is_new_user": true, "user": { "id": "…", "email": "…", "display_name": "…" } }
```

The server verifies the Apple token's RS256 signature against `https://appleid.apple.com/auth/keys`, then upserts a user row keyed by the Apple `sub` and mints an HS256 session JWT. `full_name` is only sent by Apple on the first sign-in; pass it through so the server can store a display name.

## REST API

All `/api/*` routes (except `/api/auth/**`) require `Authorization: Bearer <token>`. `/version` is public.

| Method | Path | Body / Params | Returns |
|--------|------|---------------|---------|
| POST | `/api/auth/apple` | `{identity_token, full_name?}` | 200 with `{token, expires_at, is_new_user, user}` |
| GET | `/api/games` | — | Every game, described completely enough to build its form (see below) |
| GET | `/api/games/{slug}` | — | One game of that list |
| POST | `/api/records` | Core record JSON (snake_case); optional `Idempotency-Key: <uuid>` header | 201 with stored record, attributed to caller |
| GET | `/api/records` | `game=<slug>`, `limit=<1–500>` (default 100), `cursor=<opaque>`, all optional | One page of the caller's records, newest first |
| GET | `/api/records/{id}` | — | Single record (only if owned by caller) |
| PUT | `/api/records/{id}` | Core record JSON | Updated record; validated like a new one |
| DELETE | `/api/records/{id}` | — | 204 |
| GET | `/api/stats` | `game=<slug>` optional | Plays, win rates and head-to-head results |
| GET | `/api/players` | — | Caller's saved player roster |
| POST | `/api/players` | `{name, email?, notes?}` | 201 with stored player |
| PUT | `/api/players/{id}` | `{name, email?, notes?}` | Updated player |
| DELETE | `/api/players/{id}` | — | 204 |
| DELETE | `/api/account` | `{authorization_code?}` | 204; deletes the caller's account, players and records |
| GET | `/version` | — | `{commit, record_commit, build_time}`: the server and `board-game-record` commits that are running |

All payloads use `snake_case` keys (e.g. `player_count`, `end_state`) to match the canonical record format in `board-game-record`.

On validation failure the server returns 400 with a `violations` array — each entry is a JSON Pointer (`/path/to/field`) plus a message, so clients can surface per-field errors.

### Paging

`GET /api/records` returns a bare array ordered by creation time, newest first. When there are more rows, the response has an `X-Next-Cursor` header; pass its value back as `cursor` to get the next page. No header means this was the last page. Cursors are opaque, and one the server didn't issue is a 400.

### Safe retries

Send an `Idempotency-Key` header holding a UUID with `POST /api/records` to make retries safe. Repeating a key returns the record that was stored the first time, with 201, and ignores the new body. Keys are per user; one that isn't a UUID is a 400.

### Account deletion

`DELETE /api/account` removes the user and everything that belongs to them, and the old session token is a 401 from then on. New per-user tables need `ON DELETE CASCADE` to `users`. If `APPLE_TEAM_ID`, `APPLE_KEY_ID` and `APPLE_PRIVATE_KEY` are set and the app sends Apple's `authorization_code`, the server also revokes the Sign in with Apple token. A failed revocation is logged and never blocks the deletion. Database backups keep deleted data until they expire, up to about 12 months.

### Saved players

Every player in a record is linked to a row of the caller's roster through `saved_player_id`. If the id is missing, or isn't on the caller's roster, the server finds a roster entry by name or creates one, and stores that id.

### Game list

`GET /api/games` is generated from the schemas in `board-game-record`, and so needs no edits here when a game is added. Besides the slug, name, year, identities and variants, a game has:

- `end_state_fields`: `key`, `type` (`integer` or `boolean`), `min`, `max`, `label`, `group`, in form order.
- `supports_teams`, `supports_elimination`, `is_cooperative`.
- `required_variant_count`: exactly this many variants must be chosen (Canvas: 4).
- `score_formula`: `{key: multiplier}`. A player's total is the sum of value × multiplier, a `true` counting as 1.
- `achievements`: `slug`, `name`, `description` and a machine-readable `condition`.

Members that don't apply are left out rather than sent as null. The `x-` keys behind them are described in [`SCHEMA.md`](../board-game-record/docs/SCHEMA.md#presentation-keys--what-the-apps-need-to-show-a-game).

### Stats

`GET /api/stats` counts all of the caller's records: `total_plays`, `games` (plays and last date), `players` (plays, wins, `win_rate` from 0 to 1) and `head_to_head` (one entry per pair of opponents). Everyone listed in `winners` gets a win, so a tie is a win for each. Cooperative games count towards plays and wins but not head-to-head, and teammates are not opponents. The full rules are on `StatsCalculator`.

## Local development (Docker Compose)

```bash
cp .env.example .env            # set BOARD_GAME_JWT_SECRET etc.
docker compose up -d postgres   # postgres:18.3 only
./gradlew bootRun               # runs the server on :8080 against dockerised postgres
```

Smoke test (auth rejection — actual Apple tokens come from the iOS app):

```bash
curl -s -o /dev/null -w "status=%{http_code}\n" http://localhost:8080/api/games
# → status=401

curl -s -X POST -H "Content-Type: application/json" \
  -d '{"identity_token":"not-a-jwt"}' \
  http://localhost:8080/api/auth/apple | jq
# → 401 with explanatory violation
```

## Production-style run (Docker Compose overlay)

Runs the server image and postgres together, no source mounts, logging tightened, restart policies on:

```bash
cp .env.example .env     # set BOARD_GAME_JWT_SECRET and a DB password
scripts/check-prod-env.sh
docker compose -f docker-compose.yml -f docker-compose.prod.yml up --build -d
docker compose logs -f server
```

Compose refuses to start this overlay without `BOARD_GAME_JWT_SECRET`. `scripts/check-prod-env.sh` applies the server's own rules to the resolved settings, without printing any secret, and warns if `APPLE_BUNDLE_ID` isn't the iOS app's. In this overlay the server only listens on `127.0.0.1:28080` (`BOARDGAME_HOST_PORT`), behind nginx, and Postgres publishes no port.

Note: the build context for the server image is the parent directory so the sibling `board-game-record` checkout can be copied in (see `Dockerfile` and the `build.context: ..` line in compose).

## Deployment

Production deploys itself. `scripts/webhook-server.py` receives GitHub's push webhook and starts `scripts/deploy.sh`, and `board-game-deploy.timer` runs the same script every five minutes to retry failures and catch missed webhooks. One run:

1. Fetches both repos. If the running commits are already the tips of `main`, it stops.
2. Runs `check-prod-env.sh`. Bad settings abort the deploy while the old container keeps serving.
3. Runs `wait-for-ci.sh`: every commit about to be deployed, in either repo, must have a successful **Tests** run on `main`. It waits up to 20 minutes and refuses on a failed or missing run.
4. Builds and starts the containers.
5. Polls `/version` until it reports both commits, and only then records the deploy as done.

State lives in `~/apps/board-game/state/`: `deployed` holds the last verified pair of commits, `attempts` the failed tries at the current one. A failed deploy is retried with growing pauses (5, 10, 20, 40 minutes), at most five times per pair of commits. After that a new commit or a forced run is needed:

```bash
FORCE=1 ~/apps/board-game/board-game-server/scripts/deploy.sh
```

`FORCE=1` ignores the state and the pauses. It does not skip the settings check or the CI gate.

The units in `systemd/` and `deploy/systemd/` are systemd user units. To install or update them on the server:

```bash
cp systemd/* deploy/systemd/* ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now board-game-webhook.service \
  board-game-deploy.timer board-game-backup.timer board-game-restore-test.timer
```

A deploy doesn't do this for you, so repeat it when a unit file changes.

## Backups

- `scripts/backup-db.sh` runs daily at 04:00 UTC. It dumps the database, verifies the dump is complete, uploads it to Google Drive with rclone and confirms the copy. Only then does it prune, down to 14 daily, 8 weekly and 12 monthly backups, plus the three newest on the server itself.
- `scripts/restore-test.sh` runs every Sunday at 05:00 UTC. It downloads the newest backup, restores it into a throwaway Postgres container without network access, and checks the tables and the Flyway history. It fails if the newest backup is more than two days old.

Both need rclone with a remote named `gdrive`. Follow them with `journalctl --user -u board-game-backup -u board-game-restore-test`.

To restore for real, load the newest `boardgame-YYYYMMDD.sql.gz` into an empty database with `psql`, then start the server; Flyway applies any newer migration.

## Tests

```bash
./gradlew test
```

The schema-validation suite uses every `example.json` in `../board-game-record/games/**/` as a fixture — all of them must pass. The API tests start a throwaway Postgres with Testcontainers, so Docker has to be running.

GitHub Actions runs the suite as **Tests** (`tests.yml`) on pull requests and pushes. It checks out the `board-game-record` branch with the same name, or `main` if there is none. **Verify deployment** then waits for production to report the pushed commit.

## Notes

- Variant schemas are merged onto the base schema by `SchemaValidator`, following the rules in `board-game-record/docs/SCHEMA.md`. Canvas uses them for its scoring cards.
- `coup` uses the year-disambiguated folder `coup.2012`; records must set `year_published: 2012` so the catalog resolver finds it.
