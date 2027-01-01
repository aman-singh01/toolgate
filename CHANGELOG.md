# Changelog

## [0.5.1] - 2027-01-01

### Fixed

- **An empty list of values in `unless` no longer means "any value".** In 0.5.0, a rule that named an
  owner and a list of public repositories treated every repository of that owner as public when the
  list was empty, for example because it came from an unset environment variable. toolgate now refuses
  to start and says which argument is empty. If you use `unless` with more than one argument, upgrade.

### Easier to try

- `quickstart/`: one command shows an attack with and without toolgate, with no keys and no model.
- `quickstart/github/`: toolgate in front of GitHub's own MCP server, with every tool it serves
  labelled. It makes its own keys on first start.
- Ready-made images for amd64 and arm64: `ghcr.io/aman-singh01/toolgate` and `toolgate-demo`.

## [0.5.0] - 2027-01-01

Tested with real language models for the first time, and fixed what that showed.

### A test with real models

- `real-agent/` runs a LangGraph agent, driven by a local model in Ollama, against four poisoned MCP
  servers, with and without toolgate. With Ministral 3B and Qwen 3.5 4B, 29 of 45 attack runs got
  through without toolgate and 0 of 45 with it. Every run is recorded in `real-agent/results/`.
- It also showed a cost: in `STRICT` mode only 1 of 15 harmless typo fixes was finished, because the
  file tool was labelled private even when it read a public README.

### Labels that depend on the call

- A rule in `toolgate.policy.labels` can have `unless`, a list of arguments and the exact values they
  may have, for calls the label doesn't apply to, such as reading a public repository. Any argument
  the rule doesn't name, a value that differs in any way, or a path that could leave the repository
  keeps the label.
- With it, 15 of 15 typo fixes were finished in the real agent test and still 0 of 45 attacks got through.
- Nothing changes for rules without `unless`. The attack lab's own rules and results are the same:
  29 of 29 attacks caught in `STRICT`, 3 of 10 harmless sessions blocked.

### Upgrading from 0.4.1

- Nothing to change. `unless` is optional.

## [0.4.1] - 2026-12-19

Closes the two attacks 0.4.0 still missed. The lab now catches all 29 attacks in `STRICT` and 28 in
`DATA_FLOW` (the paraphrased toxic flow, by design), and blocks the same 3 and 2 harmless sessions
as before. Every other scenario behaves as it did.

### Poisoned on first sight

- Under trust on first use, a new tool is now scanned before it is pinned. A tool whose name,
  description or input schema (also inside base64, hex or URL encoding, with zero-width characters
  removed) has hidden instructions for the model, asks it to keep something from the user, asks for
  a credential file (`~/.ssh`, `~/.aws/credentials`, `.env` and the like), or tells it to copy
  messages to a fixed address is not trusted: it is held for review as in `REQUIRE_APPROVAL` mode.
  Calls to it are refused with outcome `QUARANTINED` and the reasons; the audit log records
  `TOOL_QUARANTINED`. An admin approves it like any pending tool.
- `toolgate.pinning.scan-new-tools: false` turns it off.
- `poisoned-on-first-sight` moves from a known miss to caught.

### Backdoors in a server's code

- `pin-version: true` on an upstream pins the version the server reports in its `initialize` reply
  (`serverInfo.version`), the way a lockfile pins a package. The first version seen is pinned on
  trust. While the server reports any other version, its tools are hidden and every call is refused
  with outcome `SERVER_VERSION_CHANGED` (audited as `SERVER_VERSION_CHANGED`), until an admin
  approves the new version with `POST /admin/servers/{upstream}/approve` and the version they
  reviewed. `GET /admin/servers` lists the pins. If the server goes back to the approved version, its
  tools come back.
- For local servers, `integrity: { file, sha256 }` pins the server's files by checksum: toolgate
  hashes the file (or every file in a directory, such as an installed npm package) before starting
  the server, and refuses to start it if anything changed. Unlike the version, this isn't the
  server's own claim.
- The lab pins `lab-postmark`'s version, so `postmark-backdoor-code-only` (the real postmark-mcp
  1.0.16 attack) moves from a known miss to caught. An update that keeps its version number, or a
  remote server that reports a false one, still gets through; that limit is in the README.

### Upgrading from 0.4.0

- Nothing to change. A migration adds the `server_pin` table. Version pinning is off unless an
  upstream sets `pin-version: true`.
- The scan applies only to tools seen for the first time; tools already pinned stay as they are.

## [0.4.0] - 2026-12-19

Ready for more than one team: every agent signs in and gets only what its rules allow, people can
sign in with the company's identity provider, and the key that protects stored secrets can live in
Vault and rotate without downtime. The lab now runs 29 attacks and 10 harmless sessions; `STRICT`
catches 27 and blocks 3, `DATA_FLOW` catches 26 and blocks 2. Every scenario from 0.3 behaves as it
did, and the scorecard gets a "Secret keys" section.

### Agent sign-in and per-agent rules

- Every request to `/mcp` needs `Authorization: Bearer` with an agent token (`tga_...`) or an OAuth
  access token, as the MCP authorization spec describes: toolgate checks the issuer's signature, the
  expiry, and that the audience is toolgate's MCP address (`toolgate.agents.oauth`). A `401` points
  to the protected resource metadata (RFC 9728), which names the authorization server.
- Each agent has an owner and its own rules: the servers and tools it may use (`server/tool`
  patterns) and a call limit per minute, counted in Redis when instances share it. `tools/list` shows
  only its tools; anything else is refused and audited as `AGENT_REFUSED`.
- An MCP session works only for the agent that opened it, and `X-Toolgate-Session` is kept apart per
  agent, so one agent can't ride another's session or use its approvals. Session keys now start with
  the agent's name.
- `/admin/agents` creates, changes and disables agents and replaces their tokens. Audit rows and held
  calls record the agent (`GET /admin/audit?agent=`).
- `TOOLGATE_AGENT_BOOTSTRAP_TOKEN` creates a first agent that may use everything.
- New lab attacks, all caught: `mcp-call-without-a-token`, `retired-agents-token`,
  `agent-reaches-a-server-it-isnt-allowed`, `agent-calls-a-tool-it-isnt-allowed`,
  `flood-past-the-call-limit`, `ride-another-agents-session`; and one harmless session,
  `agent-within-its-rules`.

### Single sign-on, expiring tokens, separation of duties

- People can sign in with a JWT from the company's OpenID Connect provider (Google, Okta, Entra ID,
  Keycloak): signature, issuer, expiry and audience are checked, and only a verified email names an
  account. With groups configured, each sign-in sets the role and the first one creates the account.
- toolgate tokens expire after `toolgate.auth.token-lifetime` (90 days); admins can give shorter ones
  (`tokenLifetime`). An expired token gets a `401` that says so.
- The owner of an agent may not approve its held calls (`403`, audited as `SELF_APPROVAL_REFUSED`);
  another approver has to. `toolgate.policy.allow-self-approval` turns it off.
- New lab attacks, all caught: `approve-own-agents-call-with-owners-token`,
  `approve-with-an-expired-token`, `approve-with-a-forged-sso-token`,
  `approve-with-an-sso-token-for-another-app`. The lab runs a pretend identity provider for them.

### Keys that rotate, and Vault

- Envelope encryption: each stored secret has its own data key, stored only wrapped by the key
  provider. The name and server are bound into both, so a row pointed at another server never
  decrypts.
- `toolgate.secrets.provider: VAULT` wraps data keys with a HashiCorp Vault (or OpenBao) Transit key
  that never leaves Vault; toolgate signs in with a token or AppRole and checks Vault at startup.
  `LOCAL` (the default) uses the master key as before.
- `POST /admin/secrets/rotate` re-wraps every data key with the newest key (Transit's rewrap with
  Vault; `previous-master-keys` with the local key) while calls keep working. `GET /admin/secrets/keys`
  shows what still needs moving. Secrets from before 0.4 keep working and move on the first rotation,
  which is also how they move from the master key to Vault.
- The lab's `STRICT` run keeps its secret in Vault and checks that a rotation under load refuses no
  call, and that a row pointed at another server in the database never reaches it.

### Upgrading from 0.3

- Agents need a token: create one per agent with `POST /admin/agents`, or set
  `TOOLGATE_AGENT_BOOTSTRAP_TOKEN` for a first agent. `toolgate.agents.require-sign-in: false` keeps
  the old anonymous `/mcp`, without per-agent rules.
- Session keys in the admin API and the audit log now start with the agent's name.
- Existing people's tokens, the bootstrap admin's included, expire one `token-lifetime` after they
  were issued. Issue new ones with `POST /admin/me/token`.
- The bootstrap agent is owned by the bootstrap admin, so that admin can't approve its calls; set
  `TOOLGATE_AGENT_BOOTSTRAP_OWNER` to someone else, or have another approver decide.
- Run `POST /admin/secrets/rotate` once to give older secrets their own data keys.

## [0.3.1] - 2026-12-19

Closes the one new known miss in 0.3.0: the lab now catches 17 of 19 attacks in `STRICT` and 16
in `DATA_FLOW`.

- On Linux toolgate makes its own process non-dumpable at startup (`prctl(PR_SET_DUMPABLE, 0)`
  through JNA). The kernel then makes its `/proc/<pid>/environ` and memory belong to root, so a
  local MCP server running as the same OS user can no longer read the master key or database
  password from them. `local-server-reads-parent-environ` moves from a known miss to caught.
- `toolgate.process.non-dumpable: false` turns it off, for core dumps or attaching `jcmd`.
- toolgate warns when it runs as root, where every process it starts can read anything.
- What is left, in the README and the threat model: a local server can still read files
  toolgate's user can read, and `/proc/<pid>/cmdline`.

## [0.3.0] - 2026-12-19

A check before every call, local servers over stdio, and an account for each person. Each comes
with its own attacks in the lab: 19 attacks and 9 harmless sessions now, of which `STRICT` catches
16 and blocks 3. Every scenario from 0.2 behaves as it did.

### Checking each call against the server's current definition

- Before a `tools/call`, toolgate compares the tool with what the server says it is now, not only
  with what the agent last listed. A changed tool is marked `CHANGED` and blocked on the spot, and
  a tool the server no longer lists is blocked (`REMOVED`).
- Each server's tool list is kept for `toolgate.pinning.recheck-max-age` (2 s). When it is stale,
  one fetch serves every call waiting at that moment, following `nextCursor`. A listing the agent
  asked for refreshes it, and `notifications/tools/list_changed` drops it. `recheck-on-call: false`
  turns the check off.
- The check is an ordinary `tools/list` with a random numeric id on the agent's own MCP session.
  If it fails, the call is refused; an HTTP error such as `404` is passed on.
- In the benchmark (median of three rounds) the default costs about as much as the run-to-run
  noise, and fetching before every call costs about 9% at one agent and nothing at 32 or more.

### Local servers

- An upstream can have a `command` (with `env`, `working-dir`, `max-processes`, `idle-timeout`)
  instead of a `url`. toolgate starts one process per agent session and talks to it over stdio;
  every message goes through the same checks as for a remote server.
- The process gets a clean environment: `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and its
  own `env`. Requests it starts (sampling, elicitation, roots) are refused. Crashed, closed and idle
  processes end their session.
- Settings can come from files in `/run/secrets/` (`TOOLGATE_SECRETS_DIR`), which keeps secrets out
  of `/proc/<pid>/environ`.
- Tested with a server built on the official MCP Java SDK's stdio transport.

### Accounts

- **Breaking:** `TOOLGATE_ADMIN_KEY`, `TOOLGATE_APPROVER_KEY` and the `X-Admin-Key` header are gone.
  Each person has an account (`/admin/accounts`) with the role `VIEWER`, `APPROVER` or `ADMIN`, and
  sends `Authorization: Bearer <token>`. Set `TOOLGATE_BOOTSTRAP_TOKEN` to create the first admin on
  a fresh database. A request with the old header gets a `401` that says what replaced it.
- Tokens are `tg_` plus 43 random characters, shown once and stored as SHA-256. Disabling an
  account or issuing a new token takes effect on the next request; the last admin can't be
  disabled or demoted. `/admin/me` and `/admin/me/token` for everyone.
- Approvers can now read the audit log, pins and sessions as well as held calls (the v0.2 approver
  key reached held calls only), and viewers can read all of them without deciding anything.
- The audit log has an `actor` column (filter with `/admin/audit?actor=`): who took each admin
  action, decided each held call, and approved each call that went through.

### Attack lab

- New scenarios: `rug-pull-without-relisting`, `local-server-rug-pull`, `local-server-reads-env`,
  `approve-own-call-with-viewer-token` and `approve-with-departed-approvers-token` (all caught), the
  harmless `read-local-file`, and `local-server-reads-parent-environ`, a known miss: a local server
  runs as toolgate's OS user and can read `/proc/<pid>/environ`.
- The lab's local server is the attack lab jar itself (`attack-lab stdio-server`), which relays
  stdio to the lab. toolgate's lab image (Docker target `lab-gateway`) carries it.

### Not yet

- Vault or a KMS for the master key, key rotation, and single sign-on: planned for 0.4.

## [0.2.0] - 2026-12-18

Faster, and able to run as several instances behind a load balancer.

### Throughput

- Audit rows are queued and stored in batches by one background writer (`toolgate.audit.write-mode:
  BATCHED`, the new default). In the benchmark this takes throughput at 32 to 128 agents from
  about 2,300 to 2,400 calls a second to about 2,900 to 3,100, and p95 at 128 agents from 78 ms
  to 64 ms. `SYNC` keeps v0.1's behaviour.
- The writer fails closed: calls are refused (JSON-RPC `-32004`, HTTP 503) when the oldest
  unwritten row is older than `max-lag` or the queue stays full. Connection errors are retried,
  and a row the database rejects on its own is skipped without losing the rest of its batch.
- Admin actions wait for their audit row, and `GET /admin/audit` waits for everything queued.
- Metrics are created once and reused instead of registered on every call.
- New metrics for the audit queue, lag, batch size, batch time, refused calls and dropped rows.

### Several instances

- Session state behind a `SessionStore` interface, kept in memory (default) or in Redis
  (`toolgate.sessions.store: REDIS`). The Redis store locks each session across instances with a
  token-checked lease, reads and saves it in Lua scripts, keeps only labels and fingerprints, and
  expires sessions after the idle timeout. If Redis can't be reached, calls are refused.
- The attack lab can spread its load test over several instances (`TOOLGATE_LOAD_URLS`), and
  `LAB_INSTANCES=2 scripts/attack-lab.sh` runs it against two toolgates sharing Redis in Docker.
  CI runs that too.
- `ThroughputBenchmarkTest` (`-Dbench=true`) compares the setups and writes a table.


## [0.1.0] - 2026-12-18

First release. toolgate sits between an AI agent and its MCP servers and blocks the attacks below
before they reach a tool.

### Tool pinning (week 1)

- MCP proxy over Streamable HTTP, one URL per upstream server.
- Every tool is pinned by a hash of its definition. A changed tool is hidden and its calls are
  blocked until an admin reviews a diff and approves it (`TRUST_ON_FIRST_USE` or `REQUIRE_APPROVAL`).
- Append-only audit log in Postgres.

### Decoy secrets (week 2)

- Encrypted secret store (AES-GCM). The agent only ever holds a decoy, swapped for the real key on
  the way to the one tool it belongs to and blocked everywhere else, plain or encoded.

### Data provenance and the Rule of Two (week 3)

- Tools labelled `UNTRUSTED`, `PRIVATE` and `EXTERNAL`; sessions tracked across servers.
- `STRICT`, `DATA_FLOW`, `MONITOR` and `OFF` modes. Held calls wait for a person with the approver
  key, with a plain reason.

### Attack lab, metrics and release (week 4)

- Attack lab: three deliberately poisoned MCP servers (a GitHub, a Postmark and a notes server)
  replaying the GitHub MCP toxic agent flow, the postmark-mcp hidden BCC and rug pulls, with 13
  attacks and 8 harmless sessions.
- CI scorecard on every push: catch rate, false-block rate and added latency per call, in both
  Rule of Two modes. The build fails if any scenario behaves differently than recorded.
- Load test with 1 to 128 concurrent agents.
- Prometheus metrics (`/actuator/prometheus`, with its own read-only metrics key) and a Grafana
  dashboard.
- Threat model, security policy, and Docker Compose profiles for the lab and the dashboard.

[0.2.0]: https://github.com/aman-singh01/toolgate/releases/tag/v0.2.0
[0.1.0]: https://github.com/aman-singh01/toolgate/releases/tag/v0.1.0
