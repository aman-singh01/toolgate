#!/usr/bin/env bash
# Runs the attack lab against toolgate in Docker, with Prometheus and Grafana alongside.
#
#   scripts/attack-lab.sh                      # STRICT mode
#   TOOLGATE_RULE_OF_TWO=DATA_FLOW scripts/attack-lab.sh
#
# Uses its own Compose project, so it doesn't touch the demo's database. Needs ports 8080, 3000
# and 9091 free. When it finishes, the scorecard is in attack-lab-results/ and the dashboard stays
# up at http://localhost:3000 until you stop it.
set -uo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME=toolgate-lab
export COMPOSE_PROFILES="${COMPOSE_PROFILES:-lab,metrics}"
export TOOLGATE_PROFILES=lab
services=(toolgate)
[[ "$COMPOSE_PROFILES" == *metrics* ]] && services+=(prometheus grafana)

# A fresh database every run: the lab pins and rug-pulls tools, and old pins would carry over.
docker compose down -v --remove-orphans >/dev/null 2>&1 || true
docker compose up -d --build "${services[@]}" || exit 1
docker compose up --build --no-deps --exit-code-from attack-lab attack-lab
status=$?

rm -rf attack-lab-results
docker compose cp attack-lab:/tmp/results ./attack-lab-results >/dev/null 2>&1 \
  && echo "Scorecard: attack-lab-results/scorecard.md"
if [[ "$COMPOSE_PROFILES" == *metrics* ]]; then
  echo "Dashboard: http://localhost:3000 (Prometheus at http://localhost:9091)"
fi
echo "Stop it with: COMPOSE_PROJECT_NAME=toolgate-lab COMPOSE_PROFILES=lab,metrics docker compose down -v"
exit $status
