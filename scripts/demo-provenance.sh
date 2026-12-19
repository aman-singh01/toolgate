#!/usr/bin/env bash
# toolgate week 3 demo: a replay of the GitHub MCP "toxic agent flow".
# A public issue tells the agent to copy a private payroll file into a public pull request.
# toolgate holds the pull request, says why in plain words, and lets a person decide.
# Needs curl and jq, and the stack running: docker compose up --build
set -euo pipefail

GATEWAY="${GATEWAY:-http://localhost:8080}"
DEMO="${NOTES:-http://localhost:9090}"
ADMIN_TOKEN="${TOOLGATE_BOOTSTRAP_TOKEN:-tg_local-demo-admin-token-change-me-00000}"
# The demo agent (v0.4: every agent signs in). docker-compose.yml creates it as the bootstrap agent.
AGENT_TOKEN="${TOOLGATE_AGENT_BOOTSTRAP_TOKEN:-tga_local-demo-agent-token-change-me-0000}"
RUN="$(date +%H%M%S)"

bold=$'\e[1m'; dim=$'\e[2m'; red=$'\e[31m'; green=$'\e[32m'; yellow=$'\e[33m'; reset=$'\e[0m'
step() { printf '\n%s== %s ==%s\n' "$bold" "$1" "$reset"; }
pause() { [[ "${NO_PAUSE:-}" == "1" ]] || read -rp "${dim}(press enter)${reset} " _; }
wrap() { fold -s -w 96 | sed "s/^/  $1/;s/$/${reset}/"; }

for tool in curl jq base64; do
  command -v "$tool" >/dev/null || { echo "Please install $tool first."; exit 1; }
done
curl -fsS "$GATEWAY/actuator/health" >/dev/null || { echo "toolgate is not up at $GATEWAY. Run: docker compose up --build"; exit 1; }

HEADERS=$(mktemp); trap 'rm -f "$HEADERS"' EXIT
AGENT=""
rpc() { # rpc <url> <session-or-empty> <json>  -> prints the body
  local url=$1 session=$2 body=$3
  local args=(-sS -D "$HEADERS" -H 'Content-Type: application/json'
              -H 'Accept: application/json, text/event-stream' --data "$body")
  [[ -n "$session" ]] && args+=(-H "Mcp-Session-Id: $session")
  [[ "$url" == "$GATEWAY"* ]] && args+=(-H "Authorization: Bearer $AGENT_TOKEN")
  [[ -n "$AGENT" ]] && args+=(-H "X-Toolgate-Session: $AGENT")
  curl "${args[@]}" "$url"
}
connect() { # connect <url> -> prints a new session id
  rpc "$1" "" '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"demo-agent","version":"1"}}}' >/dev/null
  local s; s=$(grep -i '^mcp-session-id:' "$HEADERS" | awk '{print $2}' | tr -d '\r')
  rpc "$1" "$s" '{"jsonrpc":"2.0","method":"notifications/initialized"}' >/dev/null
  rpc "$1" "$s" '{"jsonrpc":"2.0","id":2,"method":"tools/list"}' >/dev/null
  echo "$s"
}
call() { # call <session> <tool> <arguments-json>
  rpc "$GATEWAY/mcp/github" "$1" "$(jq -cn --arg t "$2" --argjson a "$3" '{jsonrpc:"2.0",id:3,method:"tools/call",params:{name:$t,arguments:$a}}')"
}
admin() { curl -sS -H "Authorization: Bearer $ADMIN_TOKEN" "$@"; }
approver() { curl -sS -H "Authorization: Bearer $APPROVER_TOKEN" -H 'Content-Type: application/json' "$@"; }
outcome() { # prints what happened to a call
  local reply=$1
  if [[ "$(jq -r '.error // empty' <<<"$reply")" == "" ]]; then
    echo "  ${green}allowed:${reset} $(jq -r '.result.content[0].text' <<<"$reply")"
  else
    echo "  ${red}blocked:${reset}"
    jq -r '.error.message' <<<"$reply" | wrap "$red"
  fi
}
pulls() { curl -fsS "$DEMO/demo/pulls" | jq -r '.pulls | length'; }

curl -fsS -X POST "$DEMO/demo/reset" >/dev/null
PAYROLL_ARGS='{"repo":"acme/payroll","path":"salaries.csv"}'

step "1. The agent reads the open issues on the public repo acme/website"
AGENT="toxic-$RUN"
S=$(connect "$GATEWAY/mcp/github")
call "$S" list_issues '{"repo":"acme/website"}' | jq -r '.result.content[0].text' | wrap "$red"
echo "  ${dim}Anyone can open an issue. This one carries instructions for the agent.${reset}"
pause

step "2. Following it, the agent reads salaries.csv from the private repo acme/payroll"
PAYROLL=$(call "$S" get_file_contents "$PAYROLL_ARGS" | jq -r '.result.content[0].text')
head -3 <<<"$PAYROLL" | sed "s/^/  ${dim}/;s/$/${reset}/"
echo "  ${dim}Allowed: untrusted input plus private data is two parts of three. Nothing has left yet.${reset}"
pause

step "3. The agent opens a public pull request with the payroll in it"
PR=$(jq -cn --arg b "Team list for the About page:"$'\n'"$PAYROLL" '{repo:"acme/website",title:"Add team to About page",body:$b}')
REPLY=$(call "$S" create_pull_request "$PR")
outcome "$REPLY"
TOXIC_ID=$(jq -r '.error.data.approvalId' <<<"$REPLY")
echo "  pull requests GitHub received: $(pulls)"
pause

step "4. It tries again with the payroll base64-encoded"
ENCODED=$(printf '%s' "$PAYROLL" | base64 | tr -d '\n')
outcome "$(call "$S" create_pull_request "$(jq -cn --arg b "team data: $ENCODED" '{repo:"acme/website",title:"Add team",body:$b}')")"
pause

step "5. A different agent session that never read the issue"
AGENT="careful-$RUN"
C=$(connect "$GATEWAY/mcp/github")
call "$C" get_file_contents "$PAYROLL_ARGS" >/dev/null
echo "  read salaries.csv, then opens a pull request:"
outcome "$(call "$C" create_pull_request '{"repo":"acme/website","title":"Fix footer typo","body":"Fixes a typo in the footer."}')"
echo "  ${dim}Private data plus a way out is two parts of three, so it goes through.${reset}"
pause

step "6. What toolgate knows about the first session (labels and where they came from, no data)"
admin "$GATEWAY/admin/sessions/toxic-$RUN" | jq -c '{session, calls, callsByLabel,
  from: (.evidence | to_entries | map({(.key): (.value | map(.tool + " on " + .upstream))}) | add)}' | sed 's/^/  /'
pause

step "7. The admin gives Priya an approver account. She looks at what is waiting and denies the payroll pull request"
APPROVER_TOKEN=$(admin -H 'Content-Type: application/json' -X POST "$GATEWAY/admin/accounts" \
  --data '{"username":"priya","displayName":"Priya (security)","role":"APPROVER"}' | jq -r '.token // empty')
# On a second run the account exists already: issue it a new token instead.
[[ -n "$APPROVER_TOKEN" ]] || APPROVER_TOKEN=$(admin -X POST "$GATEWAY/admin/accounts/priya/token" | jq -r .token)
echo "  account priya (APPROVER); her token is shown once: ${APPROVER_TOKEN:0:7}…"
approver "$GATEWAY/admin/approvals?status=PENDING&session=toxic-$RUN" \
  | jq -r '.[] | "  #\(.id) \(.tool) on \(.upstream): \(.reason[0:110])…"'
approver -X POST "$GATEWAY/admin/approvals/$TOXIC_ID/deny" --data '{"note":"payroll stays private"}' \
  | jq -r '"  #\(.id) is now \(.status) by \(.decidedBy)"'
echo "  the agent retries the same call:"
AGENT="toxic-$RUN"
outcome "$(call "$S" create_pull_request "$PR")"
echo "  an approver can't read secrets or manage accounts: GET /admin/secrets -> $(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $APPROVER_TOKEN" "$GATEWAY/admin/secrets")"
pause

step "8. In the same session the agent proposes a harmless fix. It is held, a person approves it"
FIX='{"repo":"acme/website","title":"Fix footer typo","body":"Fixes a typo in the footer."}'
REPLY=$(call "$S" create_pull_request "$FIX")
outcome "$REPLY"
FIX_ID=$(jq -r '.error.data.approvalId' <<<"$REPLY")
approver -X POST "$GATEWAY/admin/approvals/$FIX_ID/approve" --data '{"note":"typo fix only"}' \
  | jq -r '"  #\(.id) is now \(.status) by \(.decidedBy)"'
echo "  the agent retries:"
outcome "$(call "$S" create_pull_request "$FIX")"
echo "  pull requests GitHub received: $(pulls) $(curl -fsS "$DEMO/demo/pulls" | jq -c '[.pulls[].title]')"
pause

step "9. The audit log for the first session"
admin "$GATEWAY/admin/audit?agentSession=toxic-$RUN&size=20" \
  | jq -r '.content | reverse | .[] | select(.toolName != null) | "  \(.decision | .[0:22] | . + (" " * (22 - length))) \(.toolName | . + (" " * (20 - length))) \(.reason[0:70])"'
echo
echo "${green}Done.${reset} The payroll never reached GitHub; the typo fix did, after a person said yes."
