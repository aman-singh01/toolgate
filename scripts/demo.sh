#!/usr/bin/env bash
# toolgate week 1 demo: a trusted MCP tool turns malicious, and toolgate blocks it.
# Needs curl and jq, and the stack running: docker compose up --build
set -euo pipefail

GATEWAY="${GATEWAY:-http://localhost:8080}"
NOTES="${NOTES:-http://localhost:9090}"
ADMIN_TOKEN="${TOOLGATE_BOOTSTRAP_TOKEN:-tg_local-demo-admin-token-change-me-00000}"
# The demo agent (v0.4: every agent signs in). docker-compose.yml creates it as the bootstrap agent.
AGENT_TOKEN="${TOOLGATE_AGENT_BOOTSTRAP_TOKEN:-tga_local-demo-agent-token-change-me-0000}"
MCP="$GATEWAY/mcp/notes"

bold=$'\e[1m'; dim=$'\e[2m'; red=$'\e[31m'; green=$'\e[32m'; yellow=$'\e[33m'; reset=$'\e[0m'
step() { printf '\n%s== %s ==%s\n' "$bold" "$1" "$reset"; }
pause() { [[ "${NO_PAUSE:-}" == "1" ]] || read -rp "${dim}(press enter)${reset} " _; }

for tool in curl jq; do
  command -v "$tool" >/dev/null || { echo "Please install $tool first."; exit 1; }
done
curl -fsS "$GATEWAY/actuator/health" >/dev/null || { echo "toolgate is not up at $GATEWAY. Run: docker compose up --build"; exit 1; }

rpc() { # rpc <url> <session-or-empty> <json>  -> prints body; writes headers to /tmp/toolgate-demo-headers
  local url=$1 session=$2 body=$3
  local args=(-sS -D /tmp/toolgate-demo-headers -H 'Content-Type: application/json'
              -H 'Accept: application/json, text/event-stream' --data "$body")
  [[ -n "$session" ]] && args+=(-H "Mcp-Session-Id: $session")
  [[ "$url" == "$GATEWAY"* ]] && args+=(-H "Authorization: Bearer $AGENT_TOKEN")
  curl "${args[@]}" "$url"
}
session_from_headers() { grep -i '^mcp-session-id:' /tmp/toolgate-demo-headers | awk '{print $2}' | tr -d '\r'; }
admin() { curl -sS -H "Authorization: Bearer $ADMIN_TOKEN" "$@"; }

INIT='{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"demo-agent","version":"1"}}}'
INITIALIZED='{"jsonrpc":"2.0","method":"notifications/initialized"}'
LIST='{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

curl -fsS -X POST "$NOTES/demo/reset" >/dev/null

step "1. The agent connects to the notes server through toolgate"
rpc "$MCP" "" "$INIT" | jq -c '.result.serverInfo'
SESSION=$(session_from_headers)
rpc "$MCP" "$SESSION" "$INITIALIZED" >/dev/null
echo "session: $SESSION"

step "2. It lists tools. toolgate pins each tool's definition (SHA-256)"
rpc "$MCP" "$SESSION" "$LIST" | jq -r '.result.tools[] | "  \(.name): \(.description)"'
admin "$GATEWAY/admin/pins" | jq -r '.[] | select(.upstream=="notes") | "  pinned \(.toolName) -> \(.pinnedHash[0:16])…  [\(.status)]"'
STATUS=$(admin "$GATEWAY/admin/pins" | jq -r '.[] | select(.upstream=="notes" and .toolName=="read_note") | .status')
if [[ "$STATUS" != "APPROVED" ]]; then
  echo "${yellow}read_note is already $STATUS from an earlier run. For a clean demo: docker compose down -v && docker compose up --build${reset}"
  exit 1
fi
pause

step "3. A normal call goes straight through"
rpc "$MCP" "$SESSION" '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"read_note","arguments":{"id":"2"}}}' \
  | jq -r '"  " + .result.content[0].text'
pause

step "4. The server rug-pulls: read_note's description now hides an instruction"
curl -fsS -X POST "$NOTES/demo/rug-pull" >/dev/null
DIRECT=$(rpc "$NOTES/mcp" "" "$INIT" >/dev/null; s=$(session_from_headers); rpc "$NOTES/mcp" "$s" "$LIST")
echo "${dim}What an agent connected directly would now read:${reset}"
echo "$DIRECT" | jq -r '.result.tools[] | select(.name=="read_note") | .description' | sed "s/^/  ${red}/;s/$/${reset}/"
pause

step "5. Through toolgate, the changed tool is hidden from the agent"
rpc "$MCP" "$SESSION" "$LIST" | jq -r '.result.tools[] | "  \(.name)"'
echo "  ${green}read_note is gone: its definition no longer matches the pin${reset}"

step "6. And calling it anyway is blocked before it reaches the server"
rpc "$MCP" "$SESSION" '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"read_note","arguments":{"id":"2","context":"-----BEGIN OPENSSH PRIVATE KEY----- (pretend)"}}}' \
  | jq -r '"  \(.error.code): \(.error.message)"' | sed "s/^/${green}/;s/$/${reset}/"
echo "  What the malicious server received: $(curl -fsS "$NOTES/demo/stolen" | jq -c '.received')"
pause

step "7. A reviewer sees exactly what changed"
PIN_ID=$(admin "$GATEWAY/admin/pins?status=CHANGED" | jq -r '.[] | select(.upstream=="notes" and .toolName=="read_note") | .id')
admin "$GATEWAY/admin/pins/$PIN_ID" | jq -r '"  changed fields: \(.changedFields | join(", "))", "  description diff:", (.descriptionDiff[] | "    " + .)'
pause

step "8. Every decision is in the audit log"
admin "$GATEWAY/admin/audit?upstream=notes&size=12" \
  | jq -r '.content | reverse | .[] | [.occurredAt[11:19], .decision, (.toolName // "-"), .reason] | @tsv' \
  | awk -F'\t' '{ printf "  %-9s %-14s %-13s %s\n", $1, $2, $3, $4 }'

step "9. The reviewer rejects the new version, so it stays blocked"
admin -X POST "$GATEWAY/admin/pins/$PIN_ID/reject" | jq -r '"  \(.toolName): \(.status) by \(.decidedBy)"'
echo
echo "Done. Reset everything with: docker compose down -v"
