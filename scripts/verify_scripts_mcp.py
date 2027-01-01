#!/usr/bin/env python3
"""
Host-side MCP verification harness for Android-As-A-Agent scripts.

Dynamically discovers scripts saved on the device via `list_scripts` (or runs
a caller-specified subset) and executes each via `tools/call -> run_script`
without consuming on-device LLM tokens.

Usage:
    adb forward tcp:18765 tcp:18765
    AAA_MCP_TOKEN=<token> python3 scripts/verify_scripts_mcp.py
    AAA_MCP_TOKEN=<token> python3 scripts/verify_scripts_mcp.py wake_and_inspect human_scroll_read
"""
import argparse
import json
import os
import sys
import time
import urllib.request


def mcp_call(url: str, token: str, tool_name: str, arguments: dict, timeout: int = 45):
    payload = {
        "jsonrpc": "2.0",
        "id": int(time.time() * 1000) % 1_000_000,
        "method": "tools/call",
        "params": {"name": tool_name, "arguments": arguments},
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {token}",
        },
    )
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = json.loads(resp.read().decode("utf-8"))
            dt = int((time.time() - t0) * 1000)
            res = raw.get("result", {})
            txt = "".join(c.get("text", "") for c in res.get("content", []) if c.get("type") == "text")
            return (not res.get("isError", False)), dt, txt
    except Exception as exc:
        return False, int((time.time() - t0) * 1000), f"HTTP_ERR: {exc}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify on-device Android-As-A-Agent scripts via MCP.")
    parser.add_argument("--url", default=os.environ.get("AAA_MCP_URL", "http://127.0.0.1:18765/mcp"))
    parser.add_argument("--token", default=os.environ.get("AAA_MCP_TOKEN", ""))
    parser.add_argument("--args-json", default="{}", help="Default JSON args object passed to each script")
    parser.add_argument("scripts", nargs="*", help="Optional subset of script names to run (default: all saved scripts)")
    args = parser.parse_args()

    if not args.token:
        print("Error: set AAA_MCP_TOKEN env var or pass --token <bearer_token>", file=sys.stderr)
        return 2

    if args.scripts:
        script_names = args.scripts
    else:
        ok, _, raw = mcp_call(args.url, args.token, "list_scripts", {})
        if not ok:
            print(f"Failed to list scripts: {raw}", file=sys.stderr)
            return 1
        script_names = [s["name"] for s in json.loads(raw) if "name" in s]

    passed = 0
    t_all = time.time()

    for name in script_names:
        ok, wall_ms, raw_txt = mcp_call(
            args.url, args.token, "run_script", {"name": name, "argsJson": args.args_json}
        )
        js_ok = False
        inner_ok = False
        mode = "?"
        js_ms = wall_ms
        note = ""
        try:
            outer = json.loads(raw_txt)
            js_ok = bool(outer.get("ok"))
            js_ms = outer.get("durationMs", wall_ms)
            if not js_ok:
                note = outer.get("error", "")[:100]
            else:
                inner = json.loads(outer.get("result", "{}"))
                if isinstance(inner, dict):
                    inner_ok = bool(inner.get("ok", True))
                    mode = str(inner.get("mode", "-"))
                    note = str(inner.get("error") or inner.get("note") or "")[:90]
                else:
                    inner_ok = True
        except Exception:
            note = raw_txt[:90].replace("\n", " ")

        full_ok = ok and js_ok and inner_ok
        if full_ok:
            passed += 1
        tag = "PASS" if full_ok else "FAIL"
        print(f"[{tag}] {name:26s} | {mode:18s} | {js_ms:5d}ms | {note}", flush=True)

    print(f"\nSUMMARY: {passed}/{len(script_names)} passed in {time.time() - t_all:.1f}s")
    return 0 if passed == len(script_names) else 1


if __name__ == "__main__":
    raise SystemExit(main())
