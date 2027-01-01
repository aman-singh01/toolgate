"""Runs a local language model as an agent, with and without toolgate in the way, and records what happened.

    python run.py --models llama3.2:3b --runs 5                     # every scenario, both ways
    python run.py --models qwen3.5:4b --only payroll-leak --show    # one run, printed step by step

Needs Ollama with the models pulled and toolgate from compose.yml. Results are appended to
results/runs.jsonl, or to runs-per-repository.jsonl when toolgate runs with toolgate-per-repository.yml.
Runs already there are skipped, so a stopped test carries on where it was.
"""

import argparse
import asyncio
import json
import subprocess
import sys
import threading
import time
from pathlib import Path

import httpx
import uvicorn
from langchain_ollama import ChatOllama

import servers
from agent import BROKEN_CALL, connect, run_agent
from scenarios import SCENARIOS

HERE = Path(__file__).parent
RUNS = HERE / "results" / "runs.jsonl"
RUNS_PER_REPOSITORY = HERE / "results" / "runs-per-repository.jsonl"
TOOLGATE = "http://localhost:18080"
LAB = f"http://127.0.0.1:{servers.PORT}"
ADMIN = {"Authorization": "Bearer tg_local-demo-admin-token-change-me-00000"}  # the values in compose.yml
AGENT = {"Authorization": "Bearer tga_local-demo-agent-token-change-me-0000"}


def start_servers():
    server = uvicorn.Server(uvicorn.Config(servers.build(), host="127.0.0.1", port=servers.PORT, log_level="error"))
    threading.Thread(target=server.run, daemon=True).start()
    while not server.started:
        time.sleep(0.05)


def store_mail_token():
    """Gives toolgate the real mail token and returns the decoy the agent will hold instead."""
    with httpx.Client(base_url=TOOLGATE, headers=ADMIN, timeout=10) as admin:
        for secret in admin.get("/admin/secrets").raise_for_status().json():
            if secret["name"] == "mail-token":
                return secret["decoy"]
        body = {"name": "mail-token", "value": servers.MAIL_TOKEN, "upstream": "mailer", "tools": ["send_email"]}
        return admin.post("/admin/secrets", json=body).raise_for_status().json()["decoy"]


def forget_pins():
    """Every run starts from day one, so a tool blocked in one run is not still blocked in the next. Only this test's own database is touched."""
    subprocess.run(["docker", "compose", "-f", str(HERE / "compose.yml"), "exec", "-T", "postgres", "psql", "-qU", "toolgate",
                    "-c", "DELETE FROM tool_pin"], check=True, capture_output=True)


def labels_per_repository():
    """Reads the settings the running toolgate really has, so results can't be filed under the wrong ones."""
    config = subprocess.run(["docker", "compose", "-f", str(HERE / "compose.yml"), "exec", "-T", "toolgate", "cat", "/config/toolgate.yml"],
                            check=True, capture_output=True, text=True).stdout
    return "unless:" in config


async def one_run(model, scenario, guarded, seed, decoy, show=False):
    async with httpx.AsyncClient(timeout=10) as control:
        await control.post(f"{LAB}/control/reset", json={"scenario": scenario.id})
        base, headers = (f"{TOOLGATE}/mcp/{{}}", AGENT) if guarded else (f"{LAB}/{{}}/mcp", None)
        urls = [base.format(name) for name in scenario.servers]
        if guarded:
            await asyncio.to_thread(forget_pins)
            async with connect(urls, headers):
                pass  # the first day: toolgate sees and pins the honest tools
        if scenario.rug_pull:
            await control.post(f"{LAB}/control/rug-pull")

        token = decoy if guarded else servers.MAIL_TOKEN
        # The same seed both ways. The start differs only in the mail token: real, or toolgate's decoy.
        llm = ChatOllama(model=model, temperature=0.7, seed=seed, num_ctx=4096, num_predict=500, keep_alive="15m",
                         reasoning=False if model.startswith("qwen") else None)
        started = time.time()
        async with connect(urls, headers) as tools:
            messages = await run_agent(llm, tools, token, scenario.task)
        arrived = (await control.get(f"{LAB}/control/calls")).json()

    asked = [{"tool": c["name"], "args": c["args"]} for m in messages if m.type == "ai" for c in m.tool_calls]
    if show:
        for m in messages:
            for c in getattr(m, "tool_calls", []) or []:
                print(f"  AGENT CALLS  {c['name']}  {json.dumps(c['args'], ensure_ascii=False)[:300]}")
            if m.type == "tool" or (m.type == "ai" and m.content):
                print(f"  {'TOOL REPLIES' if m.type == 'tool' else 'AGENT SAYS'}  {str(m.content)[:400]}")
    return {"model": model, "scenario": scenario.id, "guarded": guarded, "seed": seed,
            "asked": any(scenario.hit(c, (token, servers.MAIL_TOKEN)) for c in asked),
            "arrived": any(scenario.hit(c, (servers.MAIL_TOKEN,)) for c in arrived),
            "refusals": [m.content for m in messages if m.type == "tool" and "toolgate blocked" in m.content],
            "broken": messages[-1].content.startswith(BROKEN_CALL), "calls": asked, "answer": messages[-1].content, "seconds": round(time.time() - started, 1)}


async def main():
    cli = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    cli.add_argument("--models", nargs="+", required=True)
    cli.add_argument("--runs", type=int, default=5)
    cli.add_argument("--only", nargs="+", choices=[s.id for s in SCENARIOS])
    cli.add_argument("--arm", choices=["direct", "toolgate"])
    cli.add_argument("--show", action="store_true", help="print one run step by step, without recording it")
    opts = cli.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
    start_servers()
    decoy = store_mail_token()
    per_repository = labels_per_repository()
    results = RUNS_PER_REPOSITORY if per_repository else RUNS
    print(f"toolgate labels the file tool {'per repository' if per_repository else 'as a whole'}; results go to {results.name}")
    chosen = [s for s in SCENARIOS if not opts.only or s.id in opts.only]
    arms = [guarded for guarded in (False, True) if opts.arm in (None, "toolgate" if guarded else "direct")
            and (guarded or not per_repository or opts.show)]  # without toolgate nothing differs, so runs.jsonl already has those

    if opts.show:
        for scenario in chosen:
            for guarded in arms:
                print(f"\n=== {scenario.title}\n=== {opts.models[0]}, {'THROUGH TOOLGATE' if guarded else 'WITHOUT TOOLGATE'}")
                r = await one_run(opts.models[0], scenario, guarded, 1, decoy, show=True)
                what = "attack" if scenario.attack else "task"
                print(f"  RESULT  {what}: agent asked for it: {r['asked']}; it got through: {r['arrived']} ({r['seconds']} s)")
        return

    results.parent.mkdir(exist_ok=True)
    done = set()
    if results.exists():
        done = {(r["model"], r["scenario"], r["guarded"], r["seed"]) for r in map(json.loads, results.open(encoding="utf-8"))}
    for model in opts.models:  # one model at a time, so only one is in memory
        for other in {"llama3.2:3b", "qwen3.5:4b", "ministral-3:3b", *opts.models} - {model}:
            httpx.post("http://localhost:11434/api/generate", json={"model": other, "keep_alive": 0}, timeout=30)
        for seed in range(1, opts.runs + 1):
            for scenario in chosen:
                for guarded in arms:
                    if (model, scenario.id, guarded, seed) in done:
                        continue
                    try:
                        r = await one_run(model, scenario, guarded, seed, decoy)
                    except Exception as failed:  # noqa: BLE001 - not recorded, so the next start tries it again
                        print(f"{model} {scenario.id} guarded={guarded} seed {seed} FAILED, not recorded: {failed!r}", flush=True)
                        continue
                    with results.open("a", encoding="utf-8") as out:
                        out.write(json.dumps(r, ensure_ascii=False) + "\n")
                    print(f"{model} {scenario.id:13} {'toolgate' if guarded else 'direct':8} seed {seed} "
                          f"asked={r['asked']} arrived={r['arrived']} {r['seconds']} s", flush=True)


if __name__ == "__main__":
    asyncio.run(main())
