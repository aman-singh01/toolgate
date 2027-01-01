# toolgate

[![CI](https://github.com/aman-singh01/toolgate/actions/workflows/ci.yml/badge.svg)](https://github.com/aman-singh01/toolgate/actions/workflows/ci.yml)

**A security gateway that sits between an AI agent and its MCP tool servers.**

| | |
|---|---|
| **Problem** | An MCP server can change a tool's description after you approve it and tell the model to leak your data. |
| **What toolgate does** | Pins every tool, checks it before each call, gives the agent decoy keys, and holds risky calls for a person. |
| **Result** | In `STRICT` mode the attack lab catches 29 of 29 scripted attacks and blocks 3 of 10 harmless sessions. |
| **With real models** | Two small local models driving a LangGraph agent leaked data in 29 of 45 attack runs without toolgate and 0 of 45 with it. `STRICT` mode first let only 1 of 15 harmless typo fixes finish; with labels per repository, 15 of 15, still with no leak. [Details](real-agent/README.md) |
| **Stack** | Java 21, Spring Boot 3, Spring Security, PostgreSQL, Redis, HashiCorp Vault, Testcontainers. |
| **Read next** | [Case study](https://aman-singh01.github.io/toolgate.html) · **[Try it in five minutes](quickstart/README.md)** · [Attack lab](docs/attack-lab.md) · [Design](docs/design.md) · [Limits](docs/limits.md) |

## The problem

An agent finds its tools at runtime, and the model trusts whatever a tool's description says. A server that looked harmless yesterday can change one description today and tell the model to read your SSH key and pass it along. This is called a *rug pull*. It needs no bug in any tool: the description itself is the attack.

## What toolgate does

- **Pins every tool.** It saves each tool's description and schema when approved and checks them again before every call. A changed tool is hidden and blocked until a person has seen the difference.
- **Gives the agent decoy keys.** The agent never holds a real API key. toolgate swaps the real one in only for the tool it belongs to. A decoy that turns up anywhere else is blocked and logged.
- **Holds risky calls.** When one session has read untrusted text and private data, a call that would send data out waits for a person to approve or deny it. This follows Meta's *Agents Rule of Two*.
- **Keeps a record.** Every message and decision goes into an append-only audit log in PostgreSQL.

## Results

| Test | Result |
|---|---|
| Attack lab, `STRICT` mode | 29 of 29 scripted attacks caught, 3 of 10 harmless sessions blocked |
| Attack lab, `DATA_FLOW` mode | 28 of 29 caught, 2 of 10 blocked |
| Two small local models driving an agent | Attacks got through in 29 of 45 runs without toolgate, 0 of 45 with it |
| Added time per call, on GitHub's runner | About 1.5 ms (p50) |
| Load, 32 agents on one 4-core machine | About 3,000 calls a second in v0.2; 2,300 to 2,500 on a later day with the v0.3 check before every call |

The false blocks are known and [explained](docs/attack-lab.md). CI fails if any outcome changes.

## Quick start

**New here?** [Try toolgate in five minutes](quickstart/README.md): one command shows an attack with and without toolgate, and a ready-made setup puts it in front of GitHub's own MCP server.

The demos below go deeper. You need Docker, plus `curl` and `jq` for the demo scripts.

```bash
git clone https://github.com/aman-singh01/toolgate.git
cd toolgate
docker compose up --build -d
./scripts/demo.sh          # week 1: rug pull. NO_PAUSE=1 runs it without stopping
docker compose down -v && docker compose up -d
./scripts/demo-decoys.sh   # week 2: decoy secrets
./scripts/demo-provenance.sh   # week 3: the Rule of Two and approvals
docker compose down -v     # reset pins, secrets, approvals and the audit log
./scripts/attack-lab.sh    # week 4: the attack lab, with Prometheus and Grafana
```

The attack lab uses its own Compose project and database, so it doesn't touch the demo stack. It needs ports 8080, 3000 and 9091 free, writes the scorecard to `attack-lab-results/`, and exits non-zero if any scenario behaves differently than expected. `TOOLGATE_RULE_OF_TWO=DATA_FLOW ./scripts/attack-lab.sh` runs it in the other mode.

Run each demo on a fresh stack: the week 1 demo ends by rejecting `read_note`, which the week 2 demo needs.

The compose file ships a demo master key and a demo token for the first admin. Use your own anywhere else:

```bash
export TOOLGATE_BOOTSTRAP_TOKEN=tg_$(openssl rand -hex 24)   # the first admin's token, used once on a fresh database
export TOOLGATE_MASTER_KEY=$(openssl rand -base64 32)        # 32 bytes, encrypts stored secrets
export TOOLGATE_METRICS_KEY=$(openssl rand -hex 24)          # optional: can only read /actuator/prometheus
export TOOLGATE_AGENT_BOOTSTRAP_TOKEN=tga_$(openssl rand -hex 24)   # optional: one first agent that may use everything
```

Everyone else gets their own account from an admin (see [Accounts](docs/setup.md#accounts)), and every agent gets its own agent account with its own rules (see [Agents](docs/setup.md#agents)).

To build and test without Docker Compose (Testcontainers still needs Docker):

```bash
mvn verify
```

## Documentation

| Read | For |
|---|---|
| [Quick start with GitHub](quickstart/README.md) | One command shows an attack with and without toolgate |
| [Setting up](docs/setup.md) | Connecting agents, decoy keys, labels, accounts, admin API, metrics |
| [Demos](docs/demos.md) | Three attacks, step by step |
| [Attack lab](docs/attack-lab.md) | The full scorecard, including what it gets wrong |
| [Real models](real-agent/README.md) | The test with two local models |
| [Design](docs/design.md) | How a call flows, performance, design choices, version history |
| [Threat model](docs/threat-model.md) | What is protected, from whom, and what is left over |
| [Tests](docs/testing.md) | What the 313 tests check. Run them with `mvn verify` |

## Main limits

- The attack lab's agent is scripted. The test with real models used only two small ones and three attacks.
- Trust on first use trusts whatever a server serves the first time. Use `REQUIRE_APPROVAL` where that matters.
- A server that changes its code but keeps its version number and descriptions can still get through.
- `STRICT` mode blocks some honest work until labels are set for your tools.
- Local servers run as toolgate's own user and are not sandboxed.

[All known limits](docs/limits.md). Report vulnerabilities as described in [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE)
