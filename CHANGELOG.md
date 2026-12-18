# Changelog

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
