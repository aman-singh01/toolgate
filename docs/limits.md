# Limits

What toolgate does not do, and where its numbers stop. Back to the [README](../README.md).

## Limits

- A server's tool list is kept for 2 seconds, so a change made in that window can get one call through before toolgate sees it. `recheck-max-age: 0s` closes it.
- Agents connect over Streamable HTTP only, with no server-to-client stream on `GET` (toolgate answers `405`, as the spec allows). Upstreams can be remote (HTTP) or local (stdio).
- A local server runs as toolgate's OS user. It gets a clean environment and can't read toolgate's `/proc` entries, but it can read files that user can read and reach the network. Sandboxing local servers is not built in.
- Trust on first use trusts whatever a server serves the first time. Use `REQUIRE_APPROVAL` where that matters.
- Single sign-on takes JWTs from the identity provider; toolgate has no browser login page of its own, so people get the token from their provider's CLI or login flow. Agent tokens (`tga_`) don't expire on their own; give agents OAuth access tokens where short-lived credentials matter.
- Separation of duties knows an agent's owner, not who else might share their credentials. An approver who also controls the agent through someone else's account is not caught.
- Per-agent call limits use one-minute windows, so a burst across a window boundary can get up to twice the limit through. With the `MEMORY` session store each instance counts on its own.
- Decoys only protect credentials that pass through toolgate. A key the agent finds on disk or in an environment variable is out of reach.
- Replies are scrubbed for the exact real value only. A server that echoes the key encoded or split up gets through.
- The scanner handles the encodings listed above. Encryption, compression, or base64 that starts mid-string at an odd offset will not be caught.
- With `provider: LOCAL` the master key comes from an environment variable or a secret file; `VAULT` keeps it out of toolgate. Cloud KMS services (AWS, Google, Azure) are not built in; Vault is free and runs anywhere.
- Fingerprints catch copied text, not meaning. Private data that the model rewrites, summarises or translates before sending it out is not matched. `STRICT` mode still holds the call, because it goes by labels, not by matches; `DATA_FLOW` mode does not.
- A single shared phrase or long token counts as a match for private data, so a private file with boilerplate text can cause a false match in `DATA_FLOW` mode.
- Labels are set by hand, per tool. `unless` can lift one for calls with known arguments, such as a public repository, and it trusts that list: a repository that later turns private, or a server that ignores the argument and returns something else, is not noticed.
- With the default `MEMORY` store, session state is per instance and forgotten after the idle timeout or a restart; use `REDIS` (or sticky routing by session) to run several instances. Approvals live in Postgres either way.
- The Redis store needs a single Redis or one behind Sentinel. Redis Cluster isn't supported yet. If the Redis primary fails over before a write reaches its replica, the sessions that write touched lose their latest labels.
- Calls to different servers only count as one session if the agent sends `X-Toolgate-Session`.
- Only `tools/call` is labelled; `resources/read` and prompts are not yet.
- toolgate guards tool calls. It can't stop the model from repeating private data in its own reply to the user.
- The attack lab's agent is scripted, not a real model. It shows what toolgate does with a given sequence of calls, not how often a model would fall for each injection. The [real agent test](../real-agent/README.md) measures that for three attacks with small local models; larger models are not tested.
- A backdoor in a server's code (the real postmark-mcp attack) is invisible over MCP. toolgate catches it only through what changes around it: the server version it reports (`pin-version`, the server's own claim) or, for local servers, the checksum of its files (`integrity`). An update that keeps its version number, a remote server that lies about its version, or a backdoor already there when the checksum was taken gets through; code review and egress rules on the server are the full answer.
- The first-sight scan is a set of patterns. A poisoned description worded to avoid every one of them is pinned on trust; use `REQUIRE_APPROVAL` for servers you don't trust at all. It may also flag an unusual but honest tool, which then waits for an admin.
- With batched audit writes, a decision can be made up to `max-lag` (2 seconds by default) before it is stored. If toolgate's process is killed in that window, those rows are lost; a clean shutdown stores them first. Use `write-mode: SYNC` where every decision must be stored before its reply.
- Latency and load numbers come from one machine with the lab servers next to toolgate. Real tool servers add their own network time on top.
