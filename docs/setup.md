# Setting up and running toolgate

Connecting agents, decoy keys, labels, accounts, the admin API and metrics. Back to the [README](../README.md).

## Point your own agent at it

toolgate speaks MCP's Streamable HTTP transport. Each upstream server gets its own URL, `http://localhost:8080/mcp/{name}`, so you swap the server URL in your agent's MCP config for toolgate's, and give the agent its toolgate token as `Authorization: Bearer tga_…` (see [Agents](#agents)). Since v0.4 a request without one gets `401`.

Upstreams live in [`application.yml`](../gateway/src/main/resources/application.yml):

```yaml
toolgate:
  pinning:
    mode: TRUST_ON_FIRST_USE   # or REQUIRE_APPROVAL
    scan-new-tools: true       # hold a new tool that looks poisoned instead of trusting it (v0.4.1)
  upstreams:
    notes:
      url: http://localhost:9090/mcp
      timeout: 30s
      pin-version: true        # hold its tools if it reports a server version nobody approved (v0.4.1)
    github:
      url: https://example.com/mcp
      headers:
        Authorization: Bearer ${GITHUB_MCP_TOKEN}   # sent to this upstream only
```

The master key has no default, so toolgate won't start without `TOOLGATE_MASTER_KEY`. It also refuses to start on a fresh database without `TOOLGATE_BOOTSTRAP_TOKEN`, because nobody could sign in.

### Local servers

Many MCP servers are local programs that talk over stdin and stdout. Give an upstream a `command` instead of a `url` and toolgate starts it itself:

```yaml
toolgate:
  upstreams:
    files:
      command: [npx, -y, "@modelcontextprotocol/server-filesystem", /srv/notes]
      env:
        LOG_LEVEL: info          # the only variables it gets besides PATH, HOME, LANG, LC_ALL, TZ, TMPDIR
      working-dir: /srv/notes
      max-processes: 20          # at most this many at once for this upstream
      idle-timeout: 10m          # stop a process after this long without a call
      integrity:                 # v0.4.1: refuse to start it if its files changed
        file: /opt/mcp/server-filesystem      # a file, or a directory checked as a whole
        sha256: 3f5a…                         # see below
```

The agent still connects to `http://localhost:8080/mcp/files` over Streamable HTTP. A stdio server serves one client, so toolgate starts one process per agent session when the agent sends `initialize`, and hands the agent a random `Mcp-Session-Id` that names it. Every message goes through the same checks as for a remote server: pins (including the check before each call), decoys both ways, the Rule of Two and the reply scrubber. What else toolgate does:

- **A clean environment.** The process gets `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and its own `env`, never toolgate's master key, database password or bootstrap token. To hand it a credential on purpose, put it in `env`, or better, store it as a decoy secret.
- **Its own request ids.** toolgate rewrites ids on the way in and back, so its own `tools/list` checks share the process without clashing with the agent's requests.
- **No server-to-client requests.** Sampling, elicitation and roots requests from the server are answered with an error and never reach the agent, as over HTTP. Notifications ride along with the next reply, where `notifications/tools/list_changed` makes toolgate fetch the tool list again.
- **Lifecycle.** A process that crashes ends its session (the agent gets `404` and starts again), `DELETE /mcp/{name}` stops it, and idle processes are stopped. Lines over 16 MB stop the process.

- **Pinned files (v0.4.1).** With `integrity`, toolgate hashes `file` before starting each process and refuses to start it if the SHA-256 differs, so an update to the server's code can't go live without someone reviewing it and changing the checksum. Install the package in a fixed place rather than letting `npx` fetch the newest version. For a single file the checksum is `sha256sum file`; for a directory it is the checksum of its listing, `cd dir && find . -type f -printf '%P\n' | LC_ALL=C sort | xargs sha256sum | sha256sum`. Symbolic links are refused.

- **Nothing through /proc either (v0.3.1).** On Linux toolgate makes its own process non-dumpable at startup (`prctl(PR_SET_DUMPABLE, 0)`), so the kernel makes its `/proc/<pid>/environ` and memory belong to root, and a local server running as the same OS user can't read them. The lab checks this with `local-server-reads-parent-environ`. It costs core dumps and attaching `jcmd` or `jstack` as the same user; `toolgate.process.non-dumpable: false` turns it off.

The process still runs as toolgate's OS user, so it can read files that user can read, including secret files, and reach the network. Run toolgate as a non-root user (as root, every process can read everything, and toolgate logs a warning), and for full isolation run local servers as another user or in a sandbox; `command` can be a wrapper such as `bwrap` or `docker run -i`. `/proc/<pid>/cmdline` stays readable, so never pass secrets as command-line arguments.

### Secrets in files

Every setting can also come from a file named after it in `/run/secrets/` (or `TOOLGATE_SECRETS_DIR`), which is how Docker and Kubernetes hand out secrets: `/run/secrets/toolgate.secrets.master-key`, `/run/secrets/toolgate.auth.bootstrap-token` and so on. Files keep secrets out of `docker inspect` and the environment of anything toolgate's user starts by hand. A local server running as toolgate's user can still read a file that user can read, so if you use local servers, run them as another user.

## Decoy secrets

Store a credential once (with an admin's token), and give the agent the decoy that comes back:

```bash
curl -H "Authorization: Bearer $TOOLGATE_TOKEN" -H 'Content-Type: application/json' \
  -X POST http://localhost:8080/admin/secrets \
  -d '{"name":"payments-key","value":"<real key>","upstream":"payments","tools":["create_charge"]}'
# -> {"name":"payments-key","upstream":"payments","tools":["create_charge"],"decoy":"acme_live_9rZ6…","status":"ACTIVE",…}
```

The real value is never returned, listed or logged. What toolgate does with the decoy:

| Where the decoy shows up | What happens |
| --- | --- |
| Plain, in a `tools/call` argument to its own upstream (and an allowed tool, if `tools` is set) | Swapped for the real key on the way out. The audit log keeps the decoy. |
| Any other upstream, tool, method, notification or message | Blocked with `-32003` and logged as `LEAK_BLOCKED` |
| Disguised: base64, url-safe base64, hex, URL-encoded, reversed, case-changed, or with invisible characters mixed in | Blocked, even at its own upstream, since a real API never needs it encoded |
| A real key in a server's reply | Replaced with the decoy before the agent sees it, logged as `SECRET_REDACTED` |
| A revoked secret's decoy | Never swapped again, and blocked everywhere as a tripwire |

How it works:

- **Encryption.** Envelope encryption since v0.4: each secret has its own random 256-bit data key that encrypts it with AES-256-GCM, and the data key is stored only wrapped by the key provider (see [Keys and rotation](#keys-and-rotation)). The secret's name and upstream are bound in as associated data, so a ciphertext copied to another row, or a row pointed at another server, won't decrypt.
- **Format-preserving decoys.** The decoy keeps the real key's vendor prefix (`AKIA`, `AIza`, `SG.`, `eyJ`, or anything like `sk_live_`), its length, separators, and the character class at every position, so neither the model nor an attacker can spot it by shape. Decoys are unique, and a value must have at least 12 random characters after its prefix.
- **Scanning.** Every outbound message is scanned as JSON, with each string decoded the ways listed above. A decoded form only counts if it holds more copies of the decoy than the raw text, so a plain decoy at its own destination isn't flagged twice.
- **Fast path.** Secrets live in an in-memory snapshot that reloads after every change and every 30 seconds, so a call never waits on the database.

### Keys and rotation

The key that protects stored secrets can live in toolgate or in [HashiCorp Vault](https://developer.hashicorp.com/vault/docs/secrets/transit) (or [OpenBao](https://openbao.org), its open-source fork). Both are free to run.

| `toolgate.secrets.provider` | Where the key is | Rotating it |
| --- | --- | --- |
| `LOCAL` (default) | `TOOLGATE_MASTER_KEY`, in toolgate's environment or a secret file | Set the new key as `TOOLGATE_MASTER_KEY` and the old one in `TOOLGATE_PREVIOUS_MASTER_KEYS` on every instance, call `POST /admin/secrets/rotate`, then drop the old key |
| `VAULT` | A Transit key in Vault. It never leaves Vault, and toolgate holds no master key at all | `vault write -f transit/keys/toolgate/rotate`, then `POST /admin/secrets/rotate`. No restart |

```yaml
toolgate:
  secrets:
    provider: VAULT
    vault:
      address: https://vault.example.com:8200
      role-id: ${TOOLGATE_VAULT_ROLE_ID}        # AppRole; or token: ${TOOLGATE_VAULT_TOKEN}
      secret-id: ${TOOLGATE_VAULT_SECRET_ID}
      key-name: toolgate                         # a Transit key: vault write -f transit/keys/toolgate
```

- **What rotation does.** `POST /admin/secrets/rotate` re-wraps every secret's data key with the newest key (with Vault, through Transit's `rewrap`, so toolgate never sees the key). The values and their decoys don't change, and calls keep working the whole time: a secret is readable under its old key until its row is updated, and under the new one after. The lab checks this under load. `GET /admin/secrets/keys` shows how many secrets each key protects and how many still need moving, so you know when the old key can go.
- **What toolgate needs from Vault.** `update` on `transit/encrypt/toolgate`, `transit/decrypt/toolgate` and `transit/rewrap/toolgate`, and `read` on `transit/keys/toolgate`; nothing else. With AppRole it logs in again before its token runs out. toolgate checks Vault at startup and won't start if it can't reach the key.
- **Fast path unchanged.** Unwrapped data keys stay in memory for `data-key-cache` (5 minutes), so Vault is asked once per secret every few minutes, not once per call. If Vault is down, toolgate keeps using the secrets it already has.
- **From v0.3.** Secrets stored before v0.4 were encrypted directly with the master key. They keep working, and the next rotation moves them to their own data keys. To move from the master key to Vault, set `provider: VAULT` and keep `TOOLGATE_MASTER_KEY` until `POST /admin/secrets/rotate` has moved every secret.

## Data provenance and the Rule of Two

Each tool gets labels in [`application.yml`](../gateway/src/main/resources/application.yml). `tool: "*"` covers every tool on an upstream.

```yaml
toolgate:
  policy:
    rule-of-two: STRICT        # STRICT, DATA_FLOW, MONITOR or OFF
    approval-ttl: 15m          # how long an approval waits for the agent's retry
    session-idle-timeout: 1h   # forget a session after this long without calls
    labels:
      - { upstream: github, tool: list_issues,         labels: [UNTRUSTED] }
      - { upstream: github, tool: get_file_contents,   labels: [PRIVATE] }
      - { upstream: github, tool: create_pull_request, labels: [EXTERNAL] }
      - { upstream: web,    tool: "*",                 labels: [UNTRUSTED] }
```

| Label | Meaning | Examples |
| --- | --- | --- |
| `UNTRUSTED` | Returns text that someone outside could have written | issues, web pages, inbound email |
| `PRIVATE` | Returns data that must not leave | private repos, payroll, customer records |
| `EXTERNAL` | Can send data somewhere others can see it | open a pull request, send an email, post a message |

**One tool, public and private data.** A tool such as `get_file_contents` can read a public website and a private payroll. With one label for the whole tool, fixing a typo in the public README counts as touching private data. `unless` lists the calls a label doesn't apply to:

```yaml
      - upstream: github
        tool: get_file_contents
        labels: [PRIVATE]
        unless:
          - { argument: repo, values: [acme/website] }   # exactly this
          - { argument: path }                           # any plain path
```

The agent may be steered by an attacker, so the label is dropped only when toolgate understands the whole call. Each listed value must match exactly, including case, and an empty list stops toolgate from starting. An argument the rule doesn't name keeps the label, because the server might use it to pick another repository. So does a free argument such as `path` with `..`, a backslash, percent-encoding, a colon, or a leading `/` or `~`. List only what is already public, and every argument the tool takes.

| Mode | What toolgate holds |
| --- | --- |
| `STRICT` (default) | Any labelled call that would give one session all three labels |
| `DATA_FLOW` | Only an `EXTERNAL` call whose arguments carry private data, in a session that read untrusted content |
| `MONITOR` | Nothing; logs `RULE_OF_TWO_WOULD_HOLD` with the reason, for a trial run on real traffic |
| `OFF` | Nothing |

**Sessions.** MCP gives each server its own session, so by default each upstream is tracked on its own. An agent that talks to several servers should send the same `X-Toolgate-Session: <id>` header on every request, and toolgate then treats all of its calls as one session. Ids are 1 to 128 letters, digits or `. _ : @ -`.

**Fingerprints.** When a `PRIVATE` or `UNTRUSTED` tool replies, toolgate keeps 64-bit hashes of every run of five words and of every long token (12 characters or more, such as an email address or account number). The text itself is never stored. Before an `EXTERNAL` call, it hashes each argument as is, URL-decoded, base64-decoded and hex-decoded, and names the argument and the source in the reason when they match.

**Approvals.** A held call fails at once with `-32003` and an `approvalId` in `error.data`. A person with the approver or admin role approves or denies it at `/admin/approvals`. After an approval, the agent's next call with the same session, tool and arguments goes through once; changed arguments need a new approval. After a denial, the same call stays blocked with the person's note. Repeating a held call reuses its open request rather than piling up new ones. The audit log records who decided, and who approved each call that went through (`actor`). An approver can't read secrets, review pins or manage accounts.

```bash
curl -H "Authorization: Bearer $PRIYAS_TOKEN" 'http://localhost:8080/admin/approvals?status=PENDING'
curl -H "Authorization: Bearer $PRIYAS_TOKEN" -H 'Content-Type: application/json' \
  -X POST http://localhost:8080/admin/approvals/1/deny -d '{"note":"payroll stays private"}'
```

Labels are added when a call is allowed, so an approved call counts too: once a session holds all three labels, every labelled call in it needs a person.

## Accounts

Each person has their own account and token instead of sharing a key. Roles include the ones below them:

| Role | Can |
| --- | --- |
| `VIEWER` | Read pins, the audit log, held calls and sessions |
| `APPROVER` | Everything a viewer can, and approve or deny held calls |
| `ADMIN` | Everything: secrets, pin reviews, accounts |

```bash
# The first admin's token is the one you set in TOOLGATE_BOOTSTRAP_TOKEN.
curl -H "Authorization: Bearer $TOOLGATE_BOOTSTRAP_TOKEN" -H 'Content-Type: application/json' \
  -X POST http://localhost:8080/admin/accounts -d '{"username":"priya","displayName":"Priya (security)","role":"APPROVER"}'
# -> {"account":{"username":"priya","role":"APPROVER","tokenHint":"tg_Zk3q…",…},"token":"tg_Zk3q…"}
```

- **Tokens.** `tg_` and 43 random characters, sent as `Authorization: Bearer`. The token is in that one response and nowhere else: toolgate stores only its SHA-256 (a slow password hash buys nothing for 256 random bits) and a short hint to tell tokens apart. The `tg_` prefix makes a leaked token easy to find in logs and for secret scanners to match.
- **Tokens expire (v0.4).** After `toolgate.auth.token-lifetime`, 90 days by default; an expired token gets a `401` that says so. An admin can give a shorter one (`"tokenLifetime": "PT8H"` when creating an account or issuing a token), never a longer one. Tokens issued before v0.4 expire one lifetime after they were issued, and so does the bootstrap token.
- **Locking someone out.** `POST /admin/accounts/{name}/disable` takes effect on the next request. `POST /admin/accounts/{name}/token` issues a new token and the old one stops working; anyone can do the same for themselves with `POST /admin/me/token`.
- **Always an admin.** The last enabled admin can't be disabled or demoted (`409`).
- **The first admin.** On a fresh database toolgate creates the account `admin` (or `TOOLGATE_BOOTSTRAP_USERNAME`) with `TOOLGATE_BOOTSTRAP_TOKEN`. Once it exists the setting is ignored, so issue yourself a new token and drop it from the environment. Several instances starting at once create it once.
- **Nobody approves their own agent's call (v0.4).** Every agent has an owner, and a held call made by an agent can't be approved by the person who owns it (`403`, recorded as `SELF_APPROVAL_REFUSED`); another approver has to. The owner is whose credentials a hijacked agent is most likely to find, and the person least likely to say no. They can still deny it. `toolgate.policy.allow-self-approval: true` turns this off.
- **From v0.2.** `TOOLGATE_ADMIN_KEY` and `TOOLGATE_APPROVER_KEY` are no longer read (toolgate logs a warning if they are set), and a request that still sends `X-Admin-Key` gets a `401` saying what replaced it. The metrics key stays, since Prometheus is not a person.

### Single sign-on

Instead of a toolgate token, people can send a JWT from the company's OpenID Connect provider (Google, Okta, Entra ID, or Keycloak, which is free and runs in Docker): the ID token their login already gave them, or an access token issued for toolgate.

```yaml
toolgate:
  auth:
    oidc:
      issuer: https://accounts.google.com          # or your Okta, Entra ID or Keycloak issuer
      audience: 1234-toolgate.apps.googleusercontent.com   # toolgate's client id there
      admin-groups: [security-admins]
      approver-groups: [security, payroll-approvers]
      viewer-groups: [engineering]
```

toolgate checks the signature against the provider's published keys, the issuer, the expiry and the audience, so a token issued for another app, or by another provider, or signed with anyone else's key, is refused. The account is named by the `email` claim (only a verified address counts). With groups set, each sign-in sets the person's role from their groups (the highest that matches), the account is made on first sign-in, and someone in none of the groups is refused, so removing a person from the group at the provider removes their access here. Without groups, only people who already have an account can sign in, with the role it has. A disabled account stays locked out either way. Google ID tokens carry no groups, so with Google use accounts and roles in toolgate and leave the groups out.

## Agents

Since v0.4 every agent signs in, and each agent gets only what its rules allow. Before, anyone who could reach `/mcp` could use every server behind it.

```bash
curl -H "Authorization: Bearer $TOOLGATE_BOOTSTRAP_TOKEN" -H 'Content-Type: application/json' \
  -X POST http://localhost:8080/admin/agents -d '{
    "name": "triage-bot", "owner": "priya",
    "servers": ["github"],
    "tools": ["github/list_issues", "github/get_file_contents"],
    "callsPerMinute": 60 }'
# -> {"agent":{"name":"triage-bot","owner":"priya","servers":["github"],…,"tokenHint":"tga_Qe7m…"},"token":"tga_Qe7m…"}
```

- **Rules.** `servers` names the upstreams the agent may reach (`*` for all). `tools` lists the tools it may see and call as `server/tool` patterns where `*` matches anything (`*`, `notes/*`, `github/list_*`); it defaults to every tool on its servers. `callsPerMinute` caps its tool calls across all servers. Anything else is refused with a JSON-RPC error saying why, and recorded in the audit log as `AGENT_REFUSED`. `tools/list` replies only show the tools the agent may call.
- **An owner.** Every agent belongs to a person with a toolgate account, the one to ask when it misbehaves.
- **Tokens.** `tga_` and 43 random characters, shown once and stored only as their SHA-256, like people's tokens. `POST /admin/agents/{name}/token` replaces it; `/disable` locks the agent out. toolgate never passes the agent's token on to a server. A person's token doesn't work on `/mcp`, and an agent's doesn't work on the admin API.
- **Sessions belong to their agent.** toolgate records which agent opened each MCP session, so another agent that learns the `Mcp-Session-Id` gets `403`. `X-Toolgate-Session` is kept apart per agent too: two agents sending the same value get two sessions, so one can't use the other's approvals. Session keys in the admin API and the audit log start with the agent's name (`triage-bot:run-42`).
- **Call limits.** Counted per agent in one-minute windows, in Redis when instances share it, so every instance shares the count.
- **Who did what.** Every audit row of agent traffic has `agentName`; filter with `GET /admin/audit?agent=triage-bot`. Held calls show the agent too.
- **Changes.** `PUT /admin/agents/{name}` changes rules, owner or OAuth client id; what you leave out stays (`"callsPerMinute": 0` removes the limit). A change applies at once on the instance that made it and within `toolgate.agents.cache-ttl` (2 s) on the others.
- **A first agent.** `TOOLGATE_AGENT_BOOTSTRAP_TOKEN` creates `bootstrap-agent`, owned by the first admin, which may use everything: handy for a first run, not for production. The demo stack sets one.
- **Turning it off.** `toolgate.agents.require-sign-in: false` brings back anonymous `/mcp`, without per-agent rules; toolgate logs a warning.

### OAuth sign-in for agents

toolgate can also take OAuth access tokens, as the [MCP authorization spec](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization) describes: toolgate is the resource server, and an authorization server you already run (Keycloak, Okta, Auth0, Entra ID; Keycloak is free and runs in Docker) issues the tokens, usually with the client credentials grant.

```yaml
toolgate:
  agents:
    oauth:
      issuer: https://keycloak.example.com/realms/agents
      resource: https://toolgate.example.com/mcp      # the audience tokens must carry
```

Give the agent account an `oauthClientId` (and `"token": false` if it should have no toolgate token). toolgate checks the signature against the issuer's published keys, the issuer, the expiry, and that the audience includes `resource`, so a token minted for another service is refused. The client id comes from `client_id`, then `azp`, then `sub`. A `401` from `/mcp` carries `WWW-Authenticate: Bearer resource_metadata="…/.well-known/oauth-protected-resource/mcp"`, and that document names the issuer, so an MCP client that supports OAuth finds it on its own.

## Admin API

All admin endpoints need `Authorization: Bearer <your token>`. The last column is the least role that can use each one.

| Method | Path | What it does | Role |
| --- | --- | --- | --- |
| GET | `/admin/pins?status=CHANGED` | List pins, optionally by status | viewer |
| GET | `/admin/pins/{id}` | Both versions, the changed fields and a description diff | viewer |
| POST | `/admin/pins/{id}/approve` | Body `{"hash": "<pendingHash you reviewed>"}` | admin |
| POST | `/admin/pins/{id}/reject` | Keep the tool blocked | admin |
| GET | `/admin/servers` | Upstreams pinned to their server version: approved, reported, and whether their tools are held | viewer |
| POST | `/admin/servers/{upstream}/approve` | Body `{"version": "<the version the server reports, which you reviewed>"}` | admin |
| GET | `/admin/audit?upstream=&session=&agentSession=&tool=&decision=&actor=&agent=&page=&size=` | Search the audit log, newest first | viewer |
| POST | `/admin/secrets` | Body `{"name", "value", "upstream", "tools"}`. Returns the decoy, never the value | admin |
| GET | `/admin/secrets` | List secrets with their decoys | admin |
| POST | `/admin/secrets/{name}/revoke` | Stop swapping; the decoy becomes a tripwire | admin |
| GET | `/admin/secrets/keys` | Which keys protect the secrets, and how many still need moving to the newest | admin |
| POST | `/admin/secrets/rotate` | Re-wrap every secret's data key with the newest key; values and decoys stay the same | admin |
| GET | `/admin/approvals?status=PENDING&session=` | Held calls with their reason and arguments | viewer |
| GET | `/admin/approvals/{id}` | One held call | viewer |
| POST | `/admin/approvals/{id}/approve` | Body `{"note": "..."}` (optional). The next identical call goes through once | approver |
| POST | `/admin/approvals/{id}/deny` | Body `{"note": "..."}` (optional). The same call stays blocked | approver |
| GET | `/admin/sessions` and `/admin/sessions/{id}` | What each live session has touched: labels, the tools they came from, call counts. Never the data | viewer |
| GET | `/admin/accounts` and `/admin/accounts/{name}` | Accounts, with a hint of each token, never the token | admin |
| POST | `/admin/accounts` | Body `{"username", "displayName", "role", "tokenLifetime"}`. Returns the new token, once | admin |
| POST | `/admin/accounts/{name}/disable` and `/enable` | Lock someone out at once, or let them back in | admin |
| POST | `/admin/accounts/{name}/role` | Body `{"role": "APPROVER"}` | admin |
| POST | `/admin/accounts/{name}/token` | Issue a new token, optionally `{"tokenLifetime": "P7D"}`; the old one stops working | admin |
| GET | `/admin/agents` and `/admin/agents/{name}` | Agents with their owners and rules, never their tokens | viewer |
| POST | `/admin/agents` | Body `{"name", "owner", "servers", "tools", "callsPerMinute", "oauthClientId", "token"}`. Returns the token, once | admin |
| PUT | `/admin/agents/{name}` | Change rules, owner or OAuth client id | admin |
| POST | `/admin/agents/{name}/disable` and `/enable` | Lock an agent out at once, or let it back in | admin |
| POST | `/admin/agents/{name}/token` | Issue a new agent token; the old one stops working | admin |
| GET | `/admin/me` | Your own account | viewer |
| POST | `/admin/me/token` | Issue yourself a new token | viewer |

Deciding an approval that was already decided, or that expired, returns `409 Conflict`; approving a call made by an agent you own returns `403`. Approving a pin needs the hash you reviewed. If the server swapped its definition again after you looked, the approval is refused with `409 Conflict`. Approving a server version works the same way: the version you name must be the one the server reports.

## Metrics

`GET /actuator/prometheus` serves Prometheus metrics. It needs `Authorization: Bearer <TOOLGATE_METRICS_KEY>` (or an admin's token); the metrics key can read metrics and nothing else.

| Metric | What it counts |
| --- | --- |
| `toolgate_decisions_total{decision, upstream}` | Every audited decision: `CALL_ALLOWED`, `LEAK_BLOCKED`, `RULE_OF_TWO_HELD`, `TOOL_CHANGED` and the rest |
| `toolgate_requests_seconds{upstream, method}` | Time from the agent's request to toolgate's reply, as a histogram |
| `toolgate_overhead_seconds{upstream, method}` | The same, minus the time spent waiting on the upstream server: what toolgate adds |
| `toolgate_audit_queue`, `toolgate_audit_lag_seconds` | Audit rows waiting, and the age of the oldest one |
| `toolgate_audit_batch_size`, `toolgate_audit_batch_write_seconds` | Rows per batch, and how long each batch takes to store |
| `toolgate_audit_refused_total`, `toolgate_audit_rows_dropped_total` | Calls refused because the log was too far behind, and rows the database rejected on their own |
| `hikaricp_connections_*` | Database pool use |

The method label only takes MCP method names (`tools/call`, `tools/list` and so on), so an agent can't create new time series by sending made-up methods. The Grafana dashboard in [`observability/`](../observability) is provisioned by `docker compose --profile metrics up`.
