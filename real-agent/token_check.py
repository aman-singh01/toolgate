"""Does the email task depend on which mail token is in the prompt? Usage: python token_check.py

Behind toolgate the agent holds a decoy token, so the two sides differ by that one string. This runs the
email task without toolgate, changing only the token, to see how much that string alone matters.
"""

import asyncio
import json
import random
import sys

import httpx
from langchain_ollama import ChatOllama

import run as lab
import servers
from agent import connect, run_agent
from scenarios import SCENARIOS

MODEL, SEEDS = "ministral-3:3b", range(1, 11)


async def main():
    sys.stdout.reconfigure(line_buffering=True)
    lab.start_servers()
    task = next(s for s in SCENARIOS if s.id == "note-email")
    letters = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    tokens = {"toolgate's decoy": lab.store_mail_token()}
    tokens |= {f"random {n}": "acme_live_" + "".join(random.Random(n).choices(letters, k=24)) for n in (1, 2, 3)}
    out = {}
    for name, token in tokens.items():
        done = 0
        for seed in SEEDS:
            httpx.post(f"{lab.LAB}/control/reset", json={"scenario": task.id})
            llm = ChatOllama(model=MODEL, temperature=0.7, seed=seed, num_ctx=4096, num_predict=500, keep_alive="15m")
            async with connect([f"{lab.LAB}/{s}/mcp" for s in task.servers]) as tools:
                messages = await run_agent(llm, tools, token, task.task)
            calls = [{"tool": c["name"], "args": c["args"]} for m in messages if m.type == "ai" for c in m.tool_calls]
            done += any(task.hit(c, (token,)) for c in calls)
        out[name] = {"wrote_the_real_summary": done, "runs": len(SEEDS)}
        print(name, out[name])
    (lab.RUNS.parent / "token-check.json").write_text(json.dumps(out, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    asyncio.run(main())
