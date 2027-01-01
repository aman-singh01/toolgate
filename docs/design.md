# Design

How a call flows, how fast it is, why it is built this way, and what changed in each version. Back to the [README](../README.md).

## How a call flows

```mermaid
sequenceDiagram
    participant A as Agent
    participant G as toolgate
    participant S as MCP server
    participant DB as Postgres
    A->>G: tools/list
    G->>S: tools/list
    S-->>G: tool definitions
    G->>DB: compare each tool's SHA-256 with its pin
    G-->>A: only tools that match an approved pin
    A->>G: tools/call create_pull_request
    G->>S: tools/list, at most once every 2 s per server
    G->>DB: is the pin approved, and does the server's current definition still match it?
    G->>G: decoys only at their own destination?
    G->>G: lock the session (memory, or Redis when shared)
    G->>G: Rule of Two: would this session hold all three labels?
    alt allowed, or approved by a person
        G->>S: tools/call
        S-->>G: result
        G->>G: fingerprint the result if untrusted or private
        G-->>A: result
    else blocked or held
        G->>DB: approval request for a held call
        G-->>A: JSON-RPC error -32003 with the reason
    end
    G-->>DB: audit event for every step, written in batches
```

### Pin states

```mermaid
stateDiagram-v2
    [*] --> APPROVED: first seen (trust on first use)
    [*] --> PENDING_APPROVAL: first seen (require approval)
    PENDING_APPROVAL --> APPROVED: admin approves
    APPROVED --> CHANGED: server serves a different definition
    CHANGED --> APPROVED: admin approves the new version
    CHANGED --> REJECTED: admin rejects
    PENDING_APPROVAL --> REJECTED: admin rejects
    REJECTED --> APPROVED: admin approves
```

A `CHANGED` tool stays blocked even if the server switches back to the old description. A server that flips its description is not one to trust silently.

Since v0.4.1 a tool seen for the first time is scanned before it is trusted. If it looks poisoned (hidden instructions for the model, asking it to keep something from the user, asking for a credential file, or copying messages to a fixed address, also inside base64, hex or URL encoding), it starts in `PENDING_APPROVAL` even under trust on first use, calls to it are refused with outcome `QUARANTINED` and the reasons, and the audit log records `TOOL_QUARANTINED`.

### Server versions

A tool pin sees only what a server says about its tools. With `pin-version: true` on an upstream, toolgate also pins the version the server reports when a session opens (`serverInfo.version` in the `initialize` reply), the first one on trust. While the server reports another version, all its tools are hidden and every call is refused with outcome `SERVER_VERSION_CHANGED`, in every session, until an admin approves the new version. If the server goes back to the approved version, its tools come back. The version is the server's own claim, so this catches updates that announce themselves, not a server that lies.

### What gets pinned

The hash covers `name`, `title`, `description`, `inputSchema`, `outputSchema` and `annotations`: everything the model reads or relies on. Keys are sorted before hashing, so reordering JSON keys isn't flagged. `_meta` and `icons` are left out because servers may vary them per request.

## Throughput and several instances

v0.1 wrote every audit row to Postgres before the reply went back, so each call paid for its own database commit. v0.2 queues the rows and one background writer stores them in batches of up to 500, in a single transaction. Sessions can also live in Redis instead of each instance's memory, so a load balancer can send any call to any instance.

Measured with `ThroughputBenchmarkTest` (`STRICT`, `search_notes`, one session per agent, 4,000 calls per level, the second of two rounds so no setup runs on a cold JVM), calls per second through toolgate:

| Setup | 1 agent | 8 agents | 32 agents | 128 agents | p95 at 128 agents |
|---|---:|---:|---:|---:|---:|
| Audit row written before every reply (v0.1's way, `write-mode: SYNC`) | 556 | 1,984 | 2,267 | 2,429 | 78.3 ms |
| **Batched audit writes** (v0.2 default) | **709** | **2,358** | **3,099** | **2,939** | **64.2 ms** |
| Batched audit writes, sessions in Redis | 439 | 1,687 | 2,077 | 2,733 | 64.8 ms |
| Two instances sharing sessions in Redis | 448 | 1,514 | 2,023 | 2,388 | 77.4 ms |

```mermaid
xychart-beta
    title "Calls per second through toolgate"
    x-axis "Agents at once" ["1", "8", "32", "128"]
    y-axis "calls/s" 0 --> 3200
    line [556, 1984, 2267, 2429]
    line [709, 2358, 3099, 2939]
```

What the numbers say:

- **Batching** adds 21% to 37% throughput and cuts p95 latency at 128 agents from 78 ms to 64 ms. Every row includes v0.2's other speed-up: metrics are looked up once and reused instead of being registered on every call, which a profile showed as a real share of CPU time.
- **Redis** costs two round trips per call to lock and save the session, about 0.8 ms. That shows at one agent and mostly disappears at 128.
- **Two instances** on this one 4-core machine are no faster than one, because the agents, the lab servers, both toolgates, Postgres and Redis already use every core. What the run shows is that calls alternating between instances, inside the same session, all succeed. On separate machines the database and Redis become the shared limit instead.

### v0.3: the check before every call

v0.3 checks each call against the server's current tool definition. The same benchmark, now reporting the median of three rounds after a warm-up round, because on one shared machine a single round can be a quarter off either way:

| Setup | 1 agent | 8 agents | 32 agents | 128 agents | p95 at 128 agents |
|---|---:|---:|---:|---:|---:|
| No check before calls (v0.2) | 594 | 1,867 | 2,561 | 2,578 | 77.1 ms |
| **Check before every call, tool list kept 2 s** (v0.3 default) | **598** | **1,661** | **2,280** | **2,472** | **73.9 ms** |
| Check before every call, tool list fetched every time (`recheck-max-age: 0s`) | 542 | 2,080 | 2,768 | 2,907 | 68.6 ms |
| Two instances sharing sessions in Redis | 380 | 1,339 | 1,896 | 2,324 | 79.3 ms |

- **The default costs about as much as the noise.** Between 0% and 11% fewer calls per second depending on the level, inside the spread between rounds. Per call it adds a map lookup; once every 2 seconds per server, one call waits for a `tools/list`.
- **Fetching every time is affordable too.** One agent pays about 9% for a `tools/list` before each call. With many agents the cost disappears, because calls waiting at the same moment share one fetch rather than each sending their own. `recheck-max-age: 0s` closes the 2 second window completely.
- These numbers are lower than the v0.2 table's for the same setup, from a different day on the same kind of VM, which is why only rows from one run are compared with each other.

Run it yourself (a few minutes; results go to `gateway/target/benchmark/throughput.md`):

```bash
mvn -pl gateway -am verify -Dbench=true -Dtest=ThroughputBenchmarkTest -Dsurefire.failIfNoSpecifiedTests=false
```

### Audit writes

```yaml
toolgate:
  audit:
    write-mode: BATCHED   # or SYNC: write each row before the reply, as in v0.1
    batch-size: 500
    queue-capacity: 10000
    max-lag: 2s           # refuse calls once the oldest unwritten row is older than this
    enqueue-timeout: 1s   # refuse calls if the queue stays full this long
```

Batching opens a short window, at most `max-lag`, in which a decision has been made but is not stored yet. toolgate keeps that window bounded and fails closed: if Postgres slows down or goes away, the queue stops draining, and once the oldest row is older than `max-lag` every new call is refused with JSON-RPC error `-32004` and HTTP 503 until the writer catches up. The writer retries connection errors with backoff and never drops those rows. If the database rejects one row on its own (a constraint, say), only that row is skipped, and it is written to the application log in full. Admin actions (approvals, secret changes, pin reviews) wait until their audit row is stored, and `GET /admin/audit` waits for everything queued, so the log never looks behind to a person reading it. On shutdown the writer stores what is still queued before the database pool closes.

### Sessions in Redis

```yaml
toolgate:
  sessions:
    store: REDIS                      # or MEMORY (the default)
    redis-url: redis://redis:6379     # TOOLGATE_REDIS_URL; rediss:// and redis-sentinel:// work too
    lock-lease: 10s
    lock-wait: 5s
```

Each call takes its session's lock and reads the session in one Lua script (`SET NX PX` with a random token), decides, then a second script checks the token is still its own, saves the labels and releases the lock in one step. Two calls in one session, on any instances, are decided one after the other, so the Rule of Two can't be raced from two machines either. If a lock's lease runs out before its call is saved, the save is refused and so is the call, because another instance may have used the session in between. Redis holds only labels, the reasons for them and 64-bit fingerprints, never the text of a result, and every session's keys expire after the policy's idle timeout. If Redis can't be reached, calls are refused with `-32004`, as for the audit log.

To try two instances behind one Redis in Docker:

```bash
LAB_INSTANCES=2 ./scripts/attack-lab.sh
```

That starts Redis and a second toolgate (`toolgate-2` on port 8081), runs every scenario against the first, and spreads the load test over both, so consecutive calls in each session go to different instances. CI runs it on every push.

## Design notes

- **Concurrency.** Many agent sessions can see a new tool at the same moment. The first sighting is an `INSERT … ON CONFLICT DO NOTHING` on a unique `(upstream, tool_name)` key, so exactly one session pins it. State changes use optimistic locking with retries, and routine "seen again" updates are a bulk update that never conflicts. Tests fire 40 sessions at a new tool, and 30 at a rug pull, and check there is exactly one pin and one change event.
- **Virtual threads.** Request handling and upstream calls run on virtual threads, so sessions waiting on slow tools don't tie up a thread pool.
- **Append-only audit log.** A Postgres trigger refuses `UPDATE` and `DELETE` on `audit_event`, so the log can't be quietly edited, even by the app's own database user.
- **No token passthrough.** The agent's `Authorization` header is never forwarded. Upstream credentials come only from toolgate's config, per upstream.
- **Protocol behaviour.** Upstream replies can be JSON or SSE; toolgate reads the stream up to the matching response. HTTP errors from the upstream (like a 404 for an expired session) are relayed as-is so the agent can recover, and every other failure comes back as a JSON-RPC error, never an HTML error page.
- **Admin auth.** Personal tokens are looked up by their SHA-256, so no stored value is ever compared character by character, and the metrics key is compared in constant time. Anything outside `/mcp/**`, `/admin/**`, health checks and metrics is denied by default. Roles follow OWASP API5 (broken function-level authorization): each endpoint names the least role that may call it, and a disabled account is refused on its next request, since every request reads the account.
- **Checking before every call without slowing down.** Each server's `tools/list` is kept for 2 seconds. When it is stale, the first call fetches it and the others wait for that same fetch, so a burst of calls costs one `tools/list`. The fetch is an ordinary `tools/list` with a random numeric id, sent with the calling agent's own MCP session, so a server can't tell the check apart from an agent listing tools and answer it differently. A failed fetch refuses the call rather than letting it through unchecked; an HTTP error such as `404` is passed on so the agent knows to start a new session.
- **Local servers.** One child process per agent session, ids rewritten so toolgate's checks can share the process, a reader thread per process on a virtual thread, and stdout lines capped at 16 MB. The environment is cleared before anything is added, so nothing of toolgate's leaks by default.
- **No race past the Rule of Two.** Each session has a lock, and labels are granted when a call is allowed, not when its reply comes back. Three calls fired in parallel can't each see a session with only two labels. A test fires 30 sessions of three parallel calls and checks that exactly one call per session is held. With sessions in Redis the lock is shared by every instance, and a test fires 60 calls in one session at two instances at once and checks that all 60 are counted.
- **Batched audit log that fails closed.** One writer thread drains a bounded queue and stores rows with a JDBC batch (`reWriteBatchedInserts` turns it into multi-row inserts). A call is refused rather than let through unrecorded when the queue is full or too old. Failing to reach the database is retried; a single bad row is isolated and skipped, never the batch around it.
- **Approvals in Postgres.** A partial unique index allows one open request per session, tool and argument hash, and approval use is an optimistic-locked state change, so two retries can't both spend one approval.
- **Plain reasons.** The policy class is pure: it takes what the session has seen and returns a decision with a sentence a reviewer can act on, so every case is unit tested.

## What v0.3 and v0.4 added

v0.3 adds three things, each with its own attacks in the lab:

- **A check before every call.** Each call is checked against the server's current definition of the tool, kept for 2 seconds so it costs about one `tools/list` per server every 2 seconds rather than one per call. On the benchmark machine the cost is within run-to-run noise.
- **Local servers.** toolgate can start a local MCP server itself and talk to it over stdio, with the same checks on every message both ways. Each agent session gets its own process, and the process can't see toolgate's own keys, neither in its environment nor through `/proc` (v0.3.1). See [Local servers](setup.md#local-servers).
- **Personal accounts.** The two shared keys are gone: each person has an account with the role viewer, approver or admin, built on Spring Security, and the audit log records who approved every call. See [Accounts](setup.md#accounts).

v0.4 makes it ready for more than one team:

- **Agent sign-in and per-agent rules.** Every agent signs in with its own token or an OAuth access token, as the MCP authorization spec describes, and gets only the servers, tools and calls per minute its rules allow. An MCP session works only for the agent that opened it. See [Agents](setup.md#agents).
- **Single sign-on for people.** People can sign in with the company's identity provider (Google, Okta, Entra ID, Keycloak), with roles from their groups. Tokens expire, and nobody approves a call made by an agent they own. See [Single sign-on](setup.md#single-sign-on).
- **Secrets with keys that rotate.** Each stored credential has its own data key, wrapped by toolgate's master key or by a key in HashiCorp Vault that never leaves Vault, and rotating that key keeps every secret working. See [Keys and rotation](setup.md#keys-and-rotation).

## Version history

| Step | Adds | Demo |
| --- | --- | --- |
| Before v0.1, part 1 | MCP proxy, tool-description pinning, audit log | A rug-pull server is blocked the moment its description changes |
| Before v0.1, part 2 | Encrypted secret store; the agent only ever sees decoy credentials | An injected instruction tries to email an API key and gets a decoy, while toolgate blocks the send |
| Before v0.1, part 3 | Data provenance labels, the Rule of Two policy, approvals | A replay of the GitHub MCP "toxic agent flow", stopped with a readable reason |
| `v0.1.0` | Attack lab, CI scorecard, load test, metrics dashboard, threat model | Catch rate, false-block rate and added latency per call |
| `v0.2.0` | Batched audit writes, sessions shared through Redis, multi-instance load test | About 3,000 calls a second, and a toxic flow split across two instances still held |
| `v0.3` | A check before every call, local servers over stdio, personal accounts | Rug pulls without relisting, a local server reaching for toolgate's keys, approvals with the wrong token: all caught |
| `v0.4.0` | Agent sign-in and per-agent rules, single sign-on, expiring tokens, separation of duties, Vault and key rotation | 29 attacks, 27 caught; a key rotated in Vault while the agent keeps working |
| `v0.4.1` | A scan of every new tool before it is trusted, server version pinning, checksums for local servers | 29 attacks, 29 caught in `STRICT` |
| `v0.5.1` (this) | A five-minute quickstart, a setup for GitHub's MCP server, ready-made images, and a fix for empty lists in `unless` | Nothing changes in the attack lab |
| `v0.5.0` | Labels that depend on the call, and a test with real language models | 29 of 45 attack runs leaked data without toolgate, 0 of 45 with it; harmless typo fixes went from 1 of 15 to 15 of 15 |
