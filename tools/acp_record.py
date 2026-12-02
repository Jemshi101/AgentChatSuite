#!/usr/bin/env python3
"""Records an Agent Client Protocol (ACP) session with a real agent CLI, for docs/PROTOCOL-acp.md and test fixtures.

Acts as a minimal ACP client: initialize, session/new, then one session/prompt per --prompt. It answers the agent's
requests the way the plugin will: fs/read_text_file and fs/write_text_file on disk, terminal/* by running the command,
session/request_permission by picking an allow option. Every JSON-RPC message, both ways, goes to --out as one JSON
object per line: {"t": seconds, "dir": "send" | "recv", "msg": {...}}. The agent's stderr goes to <out>.stderr.

    tools/acp_record.py --out build/acp/cursor.ndjson --cwd /tmp/sample \
        --prompt "What does Greeting.kt do?" --prompt "Fix the typo in Greeting.kt" -- agent acp
"""

import argparse
import json
import os
import subprocess
import sys
import threading
import time
import uuid

PROTOCOL_VERSION = 1


class Recorder:
    def __init__(self, command, cwd, out, allow, timeout, plan_outcome="accepted"):
        self.cwd = cwd
        self.allow = allow
        self.plan_outcome = plan_outcome
        self.timeout = timeout
        self.start = time.monotonic()
        self.out = open(out, "w", encoding="utf-8")
        self.stderr = open(out + ".stderr", "w", encoding="utf-8")
        self.lock = threading.Lock()
        self.next_id = 0
        self.pending = {}  # id -> threading.Event, result stored in self.responses
        self.responses = {}
        self.terminals = {}
        self.cursors = []  # cursor_update ids, in order
        self.proc = subprocess.Popen(
            command, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.stderr,
            text=True, encoding="utf-8", bufsize=1,
        )
        threading.Thread(target=self._read, daemon=True).start()

    # --- wire -------------------------------------------------------------------------------------------------------

    def _log(self, direction, msg):
        with self.lock:
            self.out.write(json.dumps({"t": round(time.monotonic() - self.start, 3), "dir": direction, "msg": msg}) + "\n")
            self.out.flush()

    def _send(self, msg):
        self._log("send", msg)
        self.proc.stdin.write(json.dumps(msg) + "\n")
        self.proc.stdin.flush()

    def _read(self):
        for line in self.proc.stdout:
            line = line.strip()
            if not line:
                continue
            try:
                msg = json.loads(line)
            except ValueError:
                self._log("recv-raw", line)
                continue
            self._log("recv", msg)
            if "method" in msg and "id" in msg:
                threading.Thread(target=self._answer, args=(msg,), daemon=True).start()
            elif "id" in msg and msg["id"] in self.pending:
                self.responses[msg["id"]] = msg
                self.pending.pop(msg["id"]).set()
            elif msg.get("method") == "session/update":
                update = msg.get("params", {}).get("update", {})
                if update.get("sessionUpdate") == "cursor_update":
                    self.cursors.append(update.get("cursorId"))
                self._print_update(update)
        for event in list(self.pending.values()):
            event.set()

    def request(self, method, params, timeout=None):
        self.next_id += 1
        rid = self.next_id
        done = threading.Event()
        self.pending[rid] = done
        self._send({"jsonrpc": "2.0", "id": rid, "method": method, "params": params})
        if not done.wait(timeout or self.timeout):
            raise TimeoutError(f"{method} got no response in {timeout or self.timeout}s")
        response = self.responses.pop(rid, None)
        if response is None:
            raise RuntimeError(f"the agent exited during {method} (exit code {self.proc.poll()})")
        if "error" in response:
            raise RuntimeError(f"{method} failed: {json.dumps(response['error'])}")
        return response.get("result")

    def notify(self, method, params):
        self._send({"jsonrpc": "2.0", "method": method, "params": params})

    # --- the agent's requests ---------------------------------------------------------------------------------------

    def _answer(self, msg):
        method, params = msg["method"], msg.get("params", {})
        try:
            handler = {
                "session/request_permission": self._permission,
                "fs/read_text_file": self._read_file,
                "fs/write_text_file": self._write_file,
                "terminal/create": self._terminal_create,
                "terminal/output": self._terminal_output,
                "terminal/wait_for_exit": self._terminal_wait,
                "terminal/kill": self._terminal_kill,
                "terminal/release": self._terminal_release,
                # Cursor's extensions: a plan waits for approval; the others are notices sent with an id.
                "cursor/create_plan": self._create_plan,
                "cursor/update_todos": lambda _: {},
                "cursor/task": lambda _: {},
                "cursor/generate_image": lambda _: {},
            }.get(method)
            if handler is None:
                self._send({"jsonrpc": "2.0", "id": msg["id"], "error": {"code": -32601, "message": f"Method not found: {method}"}})
                return
            self._send({"jsonrpc": "2.0", "id": msg["id"], "result": handler(params)})
        except Exception as e:  # noqa: BLE001 - report any failure to the agent, as the plugin would
            self._send({"jsonrpc": "2.0", "id": msg["id"], "error": {"code": -32603, "message": str(e)}})

    def _permission(self, params):
        options = params.get("options", [])
        wanted = ("allow_once", "allow_always") if self.allow else ("reject_once", "reject_always")
        choice = next((o for kind in wanted for o in options if o.get("kind") == kind), None)
        title = params.get("toolCall", {}).get("title")
        print(f"  [permission] {title!r} -> {choice and choice.get('optionId')}", file=sys.stderr)
        if choice is None:
            return {"outcome": {"outcome": "cancelled"}}
        return {"outcome": {"outcome": "selected", "optionId": choice["optionId"]}}

    def _create_plan(self, params):
        print(f"  [cursor/create_plan] {params.get('name')!r} -> {self.plan_outcome}", file=sys.stderr)
        return {"outcome": {"outcome": self.plan_outcome}}

    @staticmethod
    def _read_file(params):
        with open(params["path"], encoding="utf-8") as f:
            lines = f.read().splitlines(keepends=True)
        start = max((params.get("line") or 1) - 1, 0)
        limit = params.get("limit")
        return {"content": "".join(lines[start:start + limit] if limit else lines[start:])}

    @staticmethod
    def _write_file(params):
        os.makedirs(os.path.dirname(params["path"]) or ".", exist_ok=True)
        with open(params["path"], "w", encoding="utf-8") as f:
            f.write(params["content"])
        return None

    def _terminal_create(self, params):
        env = dict(os.environ, **{v["name"]: v["value"] for v in params.get("env") or []})
        proc = subprocess.Popen(
            [params["command"], *(params.get("args") or [])], cwd=params.get("cwd") or self.cwd, env=env,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
        )
        terminal = {"proc": proc, "output": [], "limit": params.get("outputByteLimit")}
        threading.Thread(target=lambda: terminal["output"].extend(iter(proc.stdout.readline, "")), daemon=True).start()
        terminal_id = "term-" + uuid.uuid4().hex[:8]
        self.terminals[terminal_id] = terminal
        return {"terminalId": terminal_id}

    def _terminal_output(self, params):
        terminal = self.terminals[params["terminalId"]]
        text, truncated = "".join(terminal["output"]), False
        if terminal["limit"] and len(text.encode()) > terminal["limit"]:
            text, truncated = text.encode()[-terminal["limit"]:].decode(errors="ignore"), True
        code = terminal["proc"].poll()
        return {"output": text, "truncated": truncated, "exitStatus": None if code is None else {"exitCode": code, "signal": None}}

    def _terminal_wait(self, params):
        return {"exitCode": self.terminals[params["terminalId"]]["proc"].wait(), "signal": None}

    def _terminal_kill(self, params):
        self.terminals[params["terminalId"]]["proc"].kill()
        return None

    def _terminal_release(self, params):
        terminal = self.terminals.pop(params["terminalId"], None)
        if terminal and terminal["proc"].poll() is None:
            terminal["proc"].kill()
        return None

    # --- console ----------------------------------------------------------------------------------------------------

    @staticmethod
    def _print_update(update):
        kind = update.get("sessionUpdate")
        if kind == "agent_message_chunk":
            print(update.get("content", {}).get("text", ""), end="", flush=True)
        elif kind in ("tool_call", "tool_call_update"):
            print(f"\n  [{kind}] {update.get('title') or ''} {update.get('status') or ''}".rstrip(), file=sys.stderr)
        elif kind:
            print(f"\n  [{kind}]", file=sys.stderr)

    def close(self):
        try:
            self.proc.stdin.close()
            self.proc.wait(timeout=10)
        except Exception:  # noqa: BLE001
            self.proc.kill()
        self.out.close()
        self.stderr.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", required=True, help="NDJSON file for the recorded messages")
    parser.add_argument("--cwd", required=True, help="project folder the session runs in")
    parser.add_argument("--prompt", action="append", default=[], help="a message to send (repeatable, in order)")
    parser.add_argument("--deny", action="store_true", help="reject permission requests instead of allowing them")
    parser.add_argument("--no-terminal", action="store_true", help="don't offer the terminal/* capability")
    parser.add_argument("--timeout", type=float, default=300, help="seconds to wait for each response")
    parser.add_argument("--mode", help="session/set_mode to this mode id before the prompts")
    parser.add_argument("--model", help="session/set_model to this model id before the prompts")
    parser.add_argument("--client-capabilities", metavar="JSON", default="{}",
                        help="more clientCapabilities for initialize, merged in, e.g. '{\"session\": {\"cursors\": {}}}'")
    parser.add_argument("--fork", metavar="CURSOR_ID",
                        help="after the prompts, session/fork at this cursor (or 'last' for the last cursor_update's), then prompt again")
    parser.add_argument("--config", action="append", default=[], metavar="ID=VALUE",
                        help="session/set_config_option before the prompts (repeatable)")
    parser.add_argument("--load", metavar="SESSION_ID", help="session/load this session instead of session/new")
    parser.add_argument("--list", action="store_true", help="call session/list after the session starts")
    parser.add_argument("--plan-outcome", default="accepted", help="answer to cursor/create_plan (accepted, rejected, …)")
    parser.add_argument("command", nargs=argparse.REMAINDER, help="-- the agent's ACP command, e.g. -- agent acp")
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command:
        parser.error("give the agent's command after --")

    cwd = os.path.abspath(args.cwd)
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    recorder = Recorder(command, cwd, args.out, allow=not args.deny, timeout=args.timeout, plan_outcome=args.plan_outcome)
    try:
        init = recorder.request("initialize", {
            "protocolVersion": PROTOCOL_VERSION,
            "clientCapabilities": {"fs": {"readTextFile": True, "writeTextFile": True}, "terminal": not args.no_terminal,
                                   **json.loads(args.client_capabilities)},
            "clientInfo": {"name": "agentchat-recorder", "title": "Agent Chat Suite recorder", "version": "0.1.0"},
        }, timeout=60)
        print(f"initialize: protocol {init.get('protocolVersion')}, agent {json.dumps(init.get('agentInfo'))}", file=sys.stderr)
        if args.load:
            session_id = args.load
            recorder.request("session/load", {"sessionId": session_id, "cwd": cwd, "mcpServers": []}, timeout=120)
            print(f"session/load: {session_id}", file=sys.stderr)
        else:
            session = recorder.request("session/new", {"cwd": cwd, "mcpServers": []}, timeout=120)
            session_id = session["sessionId"]
            print(f"session/new: {session_id}", file=sys.stderr)
        if args.list:
            sessions = recorder.request("session/list", {"cwd": cwd}, timeout=60)
            print(f"session/list: {len((sessions or {}).get('sessions', []))} sessions", file=sys.stderr)
        if args.mode:
            recorder.request("session/set_mode", {"sessionId": session_id, "modeId": args.mode}, timeout=60)
            print(f"session/set_mode: {args.mode}", file=sys.stderr)
        if args.model:
            recorder.request("session/set_model", {"sessionId": session_id, "modelId": args.model}, timeout=60)
            print(f"session/set_model: {args.model}", file=sys.stderr)
        for option in args.config:
            config_id, _, value = option.partition("=")
            recorder.request("session/set_config_option", {"sessionId": session_id, "configId": config_id, "value": value},
                             timeout=60)
            print(f"session/set_config_option: {config_id}={value}", file=sys.stderr)
        for text in args.prompt:
            print(f"\n>>> {text}", file=sys.stderr)
            result = recorder.request("session/prompt", {"sessionId": session_id, "prompt": [{"type": "text", "text": text}]})
            print(f"\n<<< stopReason: {result.get('stopReason')}", file=sys.stderr)
        if args.fork:
            cursor = recorder.cursors[-1] if args.fork == "last" else args.fork
            forked = recorder.request("session/fork", {"sessionId": session_id, "cwd": cwd, "mcpServers": [], "cursorId": cursor}, timeout=120)
            session_id = forked["sessionId"]
            print(f"session/fork at {cursor}: {session_id}", file=sys.stderr)
            text = "What have I asked you so far in this chat? List my messages."
            print(f"\n>>> {text}", file=sys.stderr)
            result = recorder.request("session/prompt", {"sessionId": session_id, "prompt": [{"type": "text", "text": text}]})
            print(f"\n<<< stopReason: {result.get('stopReason')}", file=sys.stderr)
    except Exception as e:  # noqa: BLE001
        print(f"\nerror: {e}", file=sys.stderr)
        return 1
    finally:
        recorder.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
