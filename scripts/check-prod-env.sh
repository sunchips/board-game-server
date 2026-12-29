#!/usr/bin/env bash
#
# Checks the settings the production stack would start with, before a deploy
# replaces the running container. Never prints a secret value.
#
# It asks compose for the resolved config, so it sees exactly what the server
# container would get (.env, quoting and shell overrides included). The secret
# rules mirror JwtSecretPolicy.kt; keep the two in step.
#
# Manual usage:  ~/apps/board-game/board-game-server/scripts/check-prod-env.sh
# Exit status:   0 = safe to deploy, anything else = do not deploy

set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

docker compose -f docker-compose.yml -f docker-compose.prod.yml config --format json | python3 -c '
import json, sys

DEV_DEFAULT = "dev-only-secret-change-me-at-least-32-bytes-please"
IOS_BUNDLE_ID = "com.sanchitb.boardgamerecorder"

try:
    env = json.load(sys.stdin)["services"]["server"]["environment"]
except (ValueError, KeyError, TypeError):
    sys.exit("prod env check: could not read the compose config")

# compose prints a literal $ as $$
secret = (env.get("BOARD_GAME_JWT_SECRET") or "").replace("$$", "$").strip()
problem = None
if not secret:
    problem = "is missing or blank"
elif secret == DEV_DEFAULT:
    problem = "is unset or still the public development default"
elif len(secret.encode("utf-8")) < 32:
    problem = "is shorter than 32 bytes"

if env.get("APPLE_BUNDLE_ID") != IOS_BUNDLE_ID:
    print("prod env check: WARNING: APPLE_BUNDLE_ID is not " + IOS_BUNDLE_ID
          + "; Apple sign-in from the iOS app will be rejected", file=sys.stderr)
if problem:
    sys.exit("prod env check: FAILED: BOARD_GAME_JWT_SECRET " + problem
             + ". Set it in .env, for example to the output of: openssl rand -base64 48")
print("prod env check: OK")
'
