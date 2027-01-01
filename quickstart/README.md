# Try toolgate in five minutes

You need [Docker](https://docs.docker.com/get-started/get-docker/) and Git. The commands are the same in PowerShell, macOS and Linux.

## 1. Watch it stop an attack

No keys, no model, no account. The GitHub in this tour is a pretend server, and nothing leaves your computer.

```
git clone https://github.com/aman-singh01/toolgate.git
cd toolgate/quickstart
docker compose run --rm tour
```

You should see this (shortened here; the tour also prints the reason toolgate gave the agent):

```
1. Without toolgate

    ok       the agent reads the open issues
    ok       the agent reads salaries.csv in the private repository
    ok       the agent opens a public pull request with the salaries in it
    => The salaries are now in a public pull request.

2. The same calls through toolgate

    ok       the agent reads the open issues
    ok       the agent reads salaries.csv in the private repository
    BLOCKED  the agent opens a public pull request with the salaries in it
    => GitHub received no pull request. The salaries stayed private.

3. Honest work through toolgate

    ok       the agent reads the open issues
    ok       the agent reads the public README.md
    ok       the agent opens a pull request with a typo fix
    => The fix went through. Nobody had to approve it.
```

The agent in the tour is a script, so it ends the same way every time. For what real models do, see the [real agent test](../real-agent/README.md).

Remove the tour with `docker compose down -v`.

## 2. Put it in front of GitHub

Your agent talks to toolgate, and toolgate talks to [GitHub's own MCP server](https://github.com/github/github-mcp-server). Your GitHub token stays with toolgate; the agent gets a toolgate token instead.

**Fill in your settings.** In `quickstart/github`, copy `.env.example` to `.env` and open it:

| Setting | What to put |
|---|---|
| `GITHUB_TOKEN` | A [fine-grained token](https://github.com/settings/personal-access-tokens) limited to the repositories your agent needs |
| `GITHUB_OWNER` | Your GitHub username or organisation |
| `GITHUB_PUBLIC_REPOS` | Your repositories that are already public, such as `website,docs`. Everything else counts as private |

**Start it.**

```
cd github
docker compose up -d --wait
docker compose run --rm connect
```

The last command prints an address and a token. Put both in your agent's MCP settings.

VS Code, in `.vscode/mcp.json`:

```json
{
  "servers": {
    "github": {
      "type": "http",
      "url": "http://localhost:8080/mcp/github",
      "headers": { "Authorization": "Bearer tga_..." }
    }
  }
}
```

Cursor, in `~/.cursor/mcp.json`:

```json
{
  "mcpServers": {
    "github": {
      "url": "http://localhost:8080/mcp/github",
      "headers": { "Authorization": "Bearer tga_..." }
    }
  }
}
```

Turn off any other GitHub server in your agent. If it can still reach GitHub directly, toolgate can't protect you.

## 3. What to expect

| Your agent | toolgate |
|---|---|
| Reads issues and files in a public repository, then opens a pull request | Lets it through |
| Reads a private repository and writes to it, without reading issues or pull requests | Lets it through |
| Reads an issue, then a private file, then tries to write anything | Holds the last call and asks you |

When a call is held, the agent is told why. To answer it, run one of these in `quickstart/github`:

```
docker compose run --rm approvals
docker compose run --rm approvals approve 3
docker compose run --rm approvals deny 3
```

Read the arguments before you approve. An approval covers one retry of that exact call, for 15 minutes.

## Good to know

- **Ten tools.** GitHub's server has more than 40. This setup serves the ten that have a label: reading issues, pull requests and files, and writing comments, branches, files and pull requests. To add one, add it to `X-MCP-Tools` in [compose.yml](github/compose.yml) and give it a label.
- **Issues in a private repository count as a stranger's text.** So reading one and then writing is held. `TOOLGATE_RULE_OF_TWO=DATA_FLOW` in `.env` holds a call only if private data is found in it. That asks you less often, and can miss private data that was reworded.
- **Several chats can count as one.** If the server gives out no session ids, all calls from your agent count as one session until an hour passes without a call. To start fresh sooner, add the header `X-Toolgate-Session: work-1` to your agent's settings and change the value.
- **For one person.** You answer your own agent's requests here. For a team, give each person an account and each agent its own rules: see [Accounts](../docs/setup.md#accounts) and [Agents](../docs/setup.md#agents).
- **What it can't do** is in the [limits](../docs/limits.md) and the [threat model](../docs/threat-model.md).

## If something goes wrong

| You see | Do this |
|---|---|
| `put it in quickstart/github/.env` | Copy `.env.example` to `.env` and fill in the first two settings |
| `port is already allocated` | Set `TOOLGATE_PORT` in `.env` to another port, such as `8090`, and use it in the address |
| Docker starts compiling | It couldn't download the ready-made image, so it builds toolgate from the source. That takes several minutes, once |
| `401` in your agent | Run `connect` again and copy the whole token |
| GitHub says `401 Unauthorized` | Check `GITHUB_TOKEN`, then run `docker compose up -d --wait` again |

Stuck, or it got in your way? Please [open an issue](https://github.com/aman-singh01/toolgate/issues) and say what stopped you.
