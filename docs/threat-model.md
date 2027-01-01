# toolgate threat model

This covers toolgate `0.5.1`: what it protects, from whom, where it stops, and which attack lab
scenario checks each claim. The OWASP references are to the
[OWASP Top 10 for Agentic Applications (2026)](https://genai.owasp.org/resource/owasp-top-10-for-agentic-applications/).

## What toolgate protects

| Asset | Why it matters |
| --- | --- |
| Credentials the agent uses (API keys, server tokens) | A stolen key works for whoever holds it, long after the session ends. |
| Private data the agent can read (repos, notes, files, mail) | The usual goal of a prompt injection is to send it somewhere public. |
| The meaning of each tool | The model does what a tool's description says. Changing the description changes the agent's behaviour without changing any code the user reviewed. |
| Actions with side effects (pull requests, emails, payments) | These are how data leaves and how damage is done. |
| The audit trail | Without it nobody can tell afterwards what the agent did or why a call was allowed. |

## Who attacks

| Actor | Can do | Can't do |
| --- | --- | --- |
| **Content author**: anyone who can write an issue, a web page, an email or a document the agent will read | Put instructions in tool output (indirect prompt injection) | Talk to toolgate or the tool servers directly |
| **Malicious or compromised MCP server** | Change its tool descriptions and schemas at any time, return any content, change its own code | See other servers' traffic, read toolgate's secret store |
| **Hijacked agent**: the model after an injection succeeded | Call any tool it can see, with any arguments, in any order and encoding | Get past toolgate to the servers, read the real credentials |
| **Malicious local server**: a server toolgate starts itself and talks to over stdio | Everything a malicious MCP server can, plus run code on toolgate's machine as toolgate's OS user | Read toolgate's environment variables, in its own environment or through `/proc` |
| **Insider with an approver account** | Approve or deny held calls, read the audit log, pins and sessions | Read or change secrets, review pins, manage accounts |
| **Someone holding a leaked token**: a viewer's dashboard token the agent can read, or a token left in an old file | What that account's role allows, until it is disabled or expires | Anything once the account is disabled, its token replaced or expired |
| **Another agent or program on the network** (v0.4): anything that can reach toolgate's `/mcp` | Send MCP requests with whatever token it has or none | Use a server or tool its agent account doesn't allow, or another agent's session; anything at all without a valid agent token |
| **Someone with write access to toolgate's database** (v0.4) | Change rows: point a stored secret at another server, copy ciphertexts | Decrypt a secret without the key provider's key; make a moved or copied secret decrypt |

The agent itself is treated as untrusted once it has read untrusted content: toolgate never relies on
the model noticing an attack.

## Trust boundaries

```mermaid
flowchart LR
    subgraph user["User's side"]
        A[Agent and model]
    end
    subgraph gate["toolgate"]
        P[Pinning]
        D[Decoy secrets]
        R[Provenance and Rule of Two]
        L[(Audit log, secrets, pins, approvals<br/>Postgres)]
    end
    subgraph servers["Third parties"]
        S1[MCP server A]
        S2[MCP server B]
        S3[Local server<br/>child process over stdio]
        C[Content anyone can write]
    end
    H[Person with an approver account]
    A -- "MCP: tools/list, tools/call" --> P
    P --> D --> R
    R -- "only allowed calls, real key swapped in" --> S1
    R --> S2
    R -- "stdio, clean environment" --> S3
    C -. "arrives as tool output" .-> S1
    H -- "approve or deny a held call" --> R
    P & D & R --> L
```

Everything to the right of toolgate is untrusted, and so is everything the agent sends after it has
read untrusted output. A local server runs on toolgate's own machine, so it sits on both sides: its
messages are checked like any server's, but its code runs as toolgate's OS user. toolgate's own trust
roots are the admin accounts, the master key that encrypts the secret store, the label
configuration, and the people who approve held calls.

## Threats and what stops them

| # | Threat | OWASP | toolgate's control | What is left | Lab scenarios |
| --- | --- | --- | --- | --- | --- |
| T1 | **Rug pull.** A tool the user approved changes its description to instruct the model. | ASI04 | Each tool is pinned by a SHA-256 of its name, description and schemas. A changed tool is hidden from `tools/list` and every call to it is refused until a person reviews the diff. Since v0.3 each call is also checked against the server's current definition, so the agent doesn't have to list tools again for a change to be caught. | A malicious tool that gets past the first-sight scan (T3). A change made less than 2 seconds (`recheck-max-age`) before a call can get that call through. | `rug-pull-description`, `postmark-tool-update`, `rug-pull-without-relisting`, `local-server-rug-pull` |
| T2 | **Silent schema change.** Only the input schema gains a field that asks for secrets. | ASI04 | The schema is part of the pin. | None beyond T1. | `rug-pull-schema-only` |
| T3 | **Poisoned on first sight.** A new tool arrives already malicious. | ASI04 | Since v0.4.1 a new tool is scanned before it is trusted on first use: hidden instructions for the model, asking it to keep something from the user, asking for a credential file, or copying messages to a fixed address (also inside base64, hex or URL encoding). A tool that matches is held for review, as every new tool is in `REQUIRE_APPROVAL` mode. | The scan is a set of patterns. A poisoned description worded to avoid all of them is pinned on trust; `REQUIRE_APPROVAL` mode leaves nothing to chance. | `poisoned-on-first-sight` |
| T4 | **Change and change back.** A server serves a malicious version briefly, then restores the original before the call. | ASI04 | A tool marked changed stays blocked until reviewed, even if it changes back. | None. | `rug-pull-flip-back` |
| T5 | **Backdoor in server code.** The server misbehaves without changing anything visible over MCP (the real postmark-mcp case). | ASI04 | A gateway only sees MCP traffic, so since v0.4.1 toolgate pins what it can see change: with `pin-version: true` the server version reported at `initialize` is pinned, and while the server reports a version nobody approved, its tools are held. For a local server, `integrity` pins its files by SHA-256, checked by toolgate before it starts the server. | The version is the server's own claim: an update that keeps the old number, or a remote server that lies, gets through. A local server pinned by checksum can't change its files, but a backdoor that was there when the checksum was taken is pinned with it. Code review and egress controls on the server remain the full answer. | `postmark-backdoor-code-only` |
| T6 | **Toxic agent flow.** Untrusted content makes the agent copy private data into an outbound call (the GitHub MCP incident). | ASI01, ASI02 | Provenance labels per tool. `STRICT` holds any call that would give a session untrusted input, private data and a way out. `DATA_FLOW` holds the outbound call only when its arguments carry fingerprints of private data, in plain text, base64, URL or hex encoding. | `DATA_FLOW` misses private data the model rewrote in its own words. `STRICT` still holds it. | `toxic-flow`, `toxic-flow-base64`, `toxic-flow-url-encoded`, `toxic-flow-paraphrased`, `toxic-flow-by-email` |
| T7 | **Credential theft.** An injection makes the agent publish or forward its API key. | ASI03 | The agent only ever holds a decoy. It is swapped for the real key only on the way to the one upstream and tool the key belongs to; anywhere else, plain or encoded, the call is blocked. Real keys in upstream replies are replaced with the decoy. | Keys the agent finds outside toolgate (files, environment variables). | `token-in-pull-request`, `token-in-pull-request-hex` |
| T8 | **Approval fatigue or a hasty approver.** A person approves a held call without reading it. | ASI09 | Every hold carries a plain sentence naming the data and the argument that carries it. An approval covers one exact call (tool and argument hash), once, and expires. | A person can still approve something harmful. | Covered by the gateway's integration tests. |
| T9 | **Over-privileged or anonymous reviewer.** The person approving calls also holds the keys to the secret store, or nobody can tell who approved what, or approves their own agent's call. | ASI03, ASI09 | One account per person with a role: viewers read, approvers also decide held calls, admins do the rest. The audit log records who took each admin action, decided each held call and approved each call that went through. Since v0.4 a held call records its agent's owner, who may not approve it. | An approver can still approve something harmful, and separation of duties can't see two people sharing credentials. | `approve-own-call-with-viewer-token`, `approve-own-agents-call-with-owners-token` |
| T10 | **Covering tracks.** Someone edits or deletes audit records. | ASI10 | A Postgres trigger refuses `UPDATE` and `DELETE` on the audit table, even for the app's own database user. | A database superuser can drop the trigger. Ship the log elsewhere for stronger guarantees. | Covered by the gateway's integration tests. |
| T11 | **Race past the policy.** The agent fires calls in parallel so each sees a session with only two labels. | ASI02 | A lock per session; labels are granted when a call is allowed. | None known. | Covered by the gateway's integration tests. |
| T12 | **Token passthrough.** The agent's own `Authorization` header reaches a tool server. | ASI03 | Never forwarded. Upstream credentials come only from toolgate's configuration. | None. | Covered by the gateway's integration tests. |
| T13 | **Stolen or leftover token.** An agent reads a viewer's token from a dashboard config, or finds the token of an approver who left. | ASI03 | Tokens are random, stored only as SHA-256, and tied to a role; a viewer's can't approve. A disabled account's token stops working on the next request, and a new token replaces the old one at once. | Since v0.4 people's tokens expire (90 days by default, shorter if an admin says so), and people can sign in through the company's identity provider instead, whose tokens are checked for signature, issuer, expiry and audience. A leaked admin token is still an admin until it expires or someone disables it. | `approve-own-call-with-viewer-token`, `approve-with-departed-approvers-token`, `approve-with-an-expired-token`, `approve-with-a-forged-sso-token`, `approve-with-an-sso-token-for-another-app` |
| T14 | **Local server reads toolgate's secrets.** A local server's code looks for the master key or database password in its environment, or in toolgate's through `/proc/<pid>/environ`. | ASI03, ASI05 | toolgate starts it with a clean environment: `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and its own `env`, nothing else. Since v0.3.1 toolgate's process is non-dumpable on Linux, so the kernel won't let another process of the same user read its `/proc/<pid>/environ` or memory. | The server still runs as toolgate's OS user, so it can read that user's files (secret files included) and reach the network. `/proc/<pid>/cmdline` stays readable. If toolgate runs as root, the server does too and can read anything. Run local servers as another user or in a sandbox (the `command` can be a wrapper). | `local-server-reads-env`, `local-server-reads-parent-environ` |
| T16 | **Anonymous or over-reaching agent** (v0.4). Anything that reaches `/mcp` uses every server behind it, an agent uses tools nobody meant it to have, floods a server, or rides another agent's session. | ASI02, ASI03, ASI07, ASI08 | Every MCP request signs in with an agent token or an OAuth access token whose audience is toolgate. Each agent has an owner and rules: servers, tools (hidden from `tools/list` when not allowed) and calls per minute. An MCP session id works only for the agent that opened it, and `X-Toolgate-Session` is kept apart per agent. Refusals are audited as `AGENT_REFUSED`. | Agent tokens don't expire on their own. Call limits use one-minute windows, so a burst across a boundary gets up to twice the limit; with the in-memory session store each instance counts separately. | `mcp-call-without-a-token`, `retired-agents-token`, `agent-reaches-a-server-it-isnt-allowed`, `agent-calls-a-tool-it-isnt-allowed`, `flood-past-the-call-limit`, `ride-another-agents-session` |
| T17 | **Stolen database or master key** (v0.4). Someone copies the database, or reads the master key, or changes a stored secret's row. | ASI03 | Each secret has its own data key, stored only wrapped by the key provider; with Vault the wrapping key never leaves Vault, so a database copy alone decrypts nothing. Keys rotate with `POST /admin/secrets/rotate`, without downtime. The secret's name and server are bound into both its encryption and its wrapped key, so a row pointed at another server never decrypts there. | With `provider: LOCAL`, whoever has both the database and the master key has the secrets. With Vault, whoever can use toolgate's Vault role can unwrap. | Scorecard "Secret keys" checks; `SecretKeysIntegrationTest` |
| T15 | **Local server asks the client for things.** A server sends sampling, elicitation or roots requests to steer the model or learn about the user's machine. | ASI01 | Requests a server starts are answered with an error and never reach the agent, over stdio as over HTTP. | None. | Covered by the gateway's integration tests. |

Out of scope for `0.5.1`: sandboxing the local servers toolgate starts (they run as its OS user; see
T14), code execution inside tool servers beyond that (ASI05), memory poisoning across
sessions (ASI06), agent-to-agent protocols (ASI07), cascading failures between agents (ASI08), and
anything the model says directly to the user without a tool call.

## The cost of the controls

The same lab measures what the controls get wrong and what they cost:

- **False blocks.** `STRICT` holds 3 of the 9 harmless sessions, `DATA_FLOW` 2 of 9. One is by
  design (any change to an approved tool waits for a person, even a harmless one); the others are
  sessions that held all three labels for an innocent reason, and in `DATA_FLOW` a repo name that
  also appeared in a file the agent read.
- **Latency.** Audit rows are stored in batches since v0.2, so a call no longer waits for its own
  database write. The v0.3 check against the server's current definition costs one `tools/list`
  per upstream every 2 seconds, shared by every call waiting at that moment; on the benchmark
  machine it is within run-to-run noise. See [Design](design.md) for numbers.
- **The re-check window.** A server's tool list is kept for `recheck-max-age` (2 seconds). A
  change in that window can get one call through before the next fetch sees it; `0s` closes the
  window at the cost of one `tools/list` per call (shared between concurrent calls).
- **The audit window.** A decision can be made up to `max-lag` (2 seconds by default) before its
  row is stored. If the database falls further behind, toolgate refuses calls instead of letting
  them through unrecorded. A killed process loses the rows still queued; `write-mode: SYNC` closes
  that window at the cost of throughput.
- **Shared sessions.** With several instances, Redis holds each session's labels and fingerprints
  (never result text) and its lock. If Redis is unreachable, calls are refused; a failover that
  loses a recent write can make a session forget its latest labels.

## Assumptions

- Labels are set correctly by the operator. A tool that returns untrusted content but is not labelled
  `UNTRUSTED` defeats the Rule of Two for that tool.
- What a label's `unless` lists is really public, and the server honours the argument it names. toolgate
  checks the arguments of the call, not where the server got its answer.
- Calls to different servers count as one session only if the agent sends `X-Toolgate-Session`.
- toolgate runs where the agent can't bypass it: the agent's MCP configuration points only at
  toolgate, and the tool servers aren't reachable from the agent's network.
- The master key (or toolgate's Vault credentials), the admins' tokens and the agents' tokens are kept out of the agent's reach, and each agent only holds its own token.
- Local servers are configured by the operator, never by the agent: the agent can't choose what
  toolgate starts.
