# Security policy

toolgate is a security tool, so reports about ways around it are welcome, including ways past the
attack lab's scenarios that the scorecard doesn't count.

## Supported versions

| Version | Supported |
| --- | --- |
| 0.4.x | Yes |
| 0.3.x | Security fixes until 0.5 |
| Earlier versions and commits | No |

## Reporting a vulnerability

Please don't open a public issue for a vulnerability. Use GitHub's private reporting instead:
**Security → Report a vulnerability** on this repository. If that option isn't shown, open an
issue asking for a private contact, without any details of the problem.

Helpful details:

- the toolgate version or commit, and the pinning and Rule of Two modes
- what an attacker controls (content the agent reads, an MCP server, the agent's own calls)
- the steps, ideally as an attack lab scenario or a small MCP server that shows it
- what you expected toolgate to do and what it did

You'll get a reply within a week. Fixes go into a new release with a note in the changelog that
credits you, unless you'd rather not be named.

## What counts

In scope:

- a call that should have been held or blocked getting through (rug pulls, decoy leaks, the Rule of
  Two), outside the limits listed in the README
- reading or changing secrets, pins, approvals, accounts, agents or the audit log without the right
  role, or with a disabled account's or expired token, or with a single sign-on token that should
  have been refused
- using `/mcp` without a valid agent token, or beyond what the agent's rules allow (servers, tools,
  call limits, another agent's session)
- approving a call made by an agent you own
- decrypting a stored secret without the key provider's key, or making a moved or copied row decrypt
- a local server that toolgate starts getting hold of toolgate's own secrets in a way the README
  doesn't already list
- the real value of a stored secret reaching the agent or the wrong upstream

Known limits are listed in the README and in [docs/threat-model.md](docs/threat-model.md). Those
aren't vulnerabilities, but a way to make one of them worse than described is.

The demo servers in `demo-server` and `attack-lab` are malicious on purpose. Never point a real agent at them.
