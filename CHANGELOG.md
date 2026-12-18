# Changelog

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

[0.1.0]: https://github.com/aman-singh01/toolgate/releases/tag/v0.1.0
