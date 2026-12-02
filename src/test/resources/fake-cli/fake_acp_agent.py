"""
A stand-in for an ACP agent (`agent acp`, `agy acp`), for AcpSessionTest, using the shapes recorded in
docs/PROTOCOL-acp.md. It records every message it receives in received.jsonl next to this script. Its own requests
use ids from 0, as Cursor's do, so ids clash with the client's on purpose.

- initialize: loadSession, no resume; session/new: session "fake-1" in mode "agent", with models Auto and Fast
- session/load: replays a user message (in two chunks), an edit and a reply, then answers
- session/list: this folder's session and one from another folder
- signed out (a file named `signed-out` next to this script): session/new and session/load fail as Antigravity's do
- a client announcing `session.cursors` gets codex-acp's `cursor_update` before each message after the first;
  session/fork answers with a new session "fork-N"
- session/set_mode, session/set_model, session/set_config_option: {} (set_mode also sends current_mode_update)
- a prompt, by its text:
  - "EDIT <path>": changes "old" to "new" in that file, reported as an edit with a whole-file diff
  - "ASK": asks permission for a command (allow once / always / reject), runs it only if allowed
  - "PLAN": sends Cursor's blocking cursor/create_plan and ends the turn once answered
  - "PLANFILE": writes an Antigravity-style implementation_plan.md and ends the turn
  - "WAIT": holds the turn until session/cancel, then ends it as cancelled
  - anything else: replies "echo: <text>" in two chunks, with a plan update and a usage update
"""
import json, os, sys, threading

HERE = os.path.dirname(os.path.abspath(__file__))
lock = threading.Lock()
SESSION = "fake-1"
next_id = [0]
waiting = {}   # our request id -> callback(result)
held = []      # prompt ids held by WAIT
cursors = [False]  # whether the client asked for cursors (session.cursors)
prompts = [0]      # prompts so far
forks = [0]        # session/fork calls so far


def record(msg):
    with open(os.path.join(HERE, "received.jsonl"), "a") as f:
        f.write(json.dumps(msg) + "\n")


def send(obj):
    with lock:
        sys.stdout.write(json.dumps(obj) + "\n")
        sys.stdout.flush()


def respond(rid, result):
    send({"jsonrpc": "2.0", "id": rid, "result": result})


def update(u):
    send({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": SESSION, "update": u}})


def ask(method, params, callback):
    rid = next_id[0]
    next_id[0] += 1
    waiting[rid] = callback
    send({"jsonrpc": "2.0", "id": rid, "method": method, "params": params})


def end(rid, reason="end_turn"):
    respond(rid, {"stopReason": reason})


def prompt(rid, text):
    if text.startswith("EDIT "):
        path = text[5:].strip()
        old = open(path).read()
        new = old.replace("old", "new")
        update({"sessionUpdate": "tool_call", "toolCallId": "call-1\nfc_1", "title": "Edit", "kind": "edit", "status": "pending", "rawInput": {}})
        open(path, "w").write(new)
        update({"sessionUpdate": "tool_call_update", "toolCallId": "call-1\nfc_1", "status": "completed",
                "content": [{"type": "diff", "path": path, "oldText": old, "newText": new}]})
        update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Edited."}})
        end(rid)
    elif text == "ASK":
        call = {"toolCallId": "call-2", "title": "`echo hi`", "kind": "execute", "status": "pending", "rawInput": {"command": "echo hi"}}
        update(dict(call, sessionUpdate="tool_call"))
        options = [{"optionId": "allow-once", "name": "Allow once", "kind": "allow_once"},
                   {"optionId": "allow-always", "name": "Allow always", "kind": "allow_always"},
                   {"optionId": "reject-once", "name": "Reject", "kind": "reject_once"}]
        def answered(result):
            outcome = result.get("outcome", {})
            if outcome.get("outcome") == "selected" and outcome.get("optionId", "").startswith("allow"):
                update({"sessionUpdate": "tool_call_update", "toolCallId": "call-2", "status": "completed",
                        "rawOutput": {"exitCode": 0, "stdout": "hi\n", "stderr": ""}})
            else:
                update({"sessionUpdate": "tool_call_update", "toolCallId": "call-2", "status": "failed"})
            end(rid)
        ask("session/request_permission", {"sessionId": SESSION, "options": options,
            "toolCall": dict(call, content=[{"type": "content", "content": {"type": "text", "text": "Not in allowlist: echo"}}])}, answered)
    elif text == "PLAN":
        ask("cursor/create_plan", {"toolCallId": "call-3", "name": "Add farewell", "overview": "One function.",
            "plan": "Add farewell(name) next to greeting.", "todos": [], "isProject": False, "phases": []},
            lambda result: end(rid))
    elif text == "PLANFILE":
        path = os.path.join(HERE, "home", ".gemini", "antigravity-cli", "brain", SESSION, "implementation_plan.md")
        plan = "# Add farewell\n\nAdd farewell(name)."
        update({"sessionUpdate": "tool_call", "toolCallId": "call-4", "title": "File implementation_plan.md", "kind": "edit", "status": "in_progress",
                "locations": [{"path": path}], "rawInput": {"Path": path}})
        update({"sessionUpdate": "tool_call_update", "toolCallId": "call-4", "status": "completed",
                "content": [{"type": "diff", "path": path, "newText": plan}]})
        update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Please review the plan."}})
        end(rid)
    elif text.startswith("SNIPPET "):
        # Codex's apply_patch: snippets of the change when it starts, nothing when it completes.
        path = text[8:].strip()
        old = open(path).read()
        update({"sessionUpdate": "tool_call", "toolCallId": "patch-1", "kind": "edit", "title": "Editing files", "status": "in_progress",
                "content": [{"type": "diff", "path": path, "oldText": "val old", "newText": "val new", "_meta": {"kind": "update"}}]})
        open(path, "w").write(old.replace("val old", "val new"))
        update({"sessionUpdate": "tool_call_update", "toolCallId": "patch-1", "status": "completed"})
        end(rid)
    elif text == "SHELL":
        # Codex's commands: output and exit code in _meta.
        update({"sessionUpdate": "tool_call", "toolCallId": "exec-1", "kind": "execute", "title": "ls", "status": "in_progress",
                "rawInput": {"command": "ls"}, "content": [{"type": "terminal", "terminalId": "exec-1"}]})
        update({"sessionUpdate": "tool_call_update", "toolCallId": "exec-1", "status": "completed",
                "_meta": {"terminal_output_delta": {"data": "Greeting.kt\n", "terminal_id": "exec-1"},
                          "terminal_exit": {"exit_code": 0, "signal": None, "terminal_id": "exec-1"}}})
        end(rid)
    elif text == "PLANASK":
        # Codex's plan: a permission request to leave plan mode; allowed, it builds in the same turn.
        def answered(result):
            outcome = result.get("outcome", {})
            if outcome.get("optionId") == "implement_plan":
                update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "Built."}})
            end(rid)
        ask("session/request_permission", {"sessionId": SESSION,
            "toolCall": {"toolCallId": "plan-review:1", "kind": "switch_mode", "status": "pending", "title": "Implement this plan?",
                         "rawInput": {"plan": "# Add farewell\n\nAdd farewell(name)."}},
            "options": [{"optionId": "implement_plan", "name": "Yes, implement this plan", "kind": "allow_once"},
                        {"optionId": "revise_plan", "name": "No, and tell Codex what to do differently", "kind": "reject_once"}]}, answered)
    elif text == "WAIT":
        held.append(rid)
    else:
        update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "echo: "}})
        update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": text}})
        update({"sessionUpdate": "plan", "entries": [{"content": "Reply", "priority": "medium", "status": "completed"}]})
        update({"sessionUpdate": "usage_update", "used": 1200, "size": 200000})
        end(rid)


for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    msg = json.loads(line)
    record(msg)
    method, rid, params = msg.get("method"), msg.get("id"), msg.get("params", {})
    if method is None:
        callback = waiting.pop(rid, None)
        if callback:
            threading.Thread(target=callback, args=(msg.get("result", {}),), daemon=True).start()
    elif method == "initialize":
        # Like codex-acp: a client that announces session.cursors gets a cursor before each message after the first.
        cursors[0] = "cursors" in (params.get("clientCapabilities", {}).get("session") or {})
        respond(rid, {"protocolVersion": 1, "agentCapabilities": {"loadSession": True, "sessionCapabilities": {"list": {}, "fork": {}}}, "authMethods": []})
    elif method == "session/fork":
        forks[0] += 1
        respond(rid, {"sessionId": f"fork-{forks[0]}", "modes": {"currentModeId": "agent", "availableModes": []}})
    elif method in ("session/new", "session/load") and os.path.exists(os.path.join(HERE, "signed-out")):
        send({"jsonrpc": "2.0", "id": rid, "error": {"code": -32000, "message": "Authentication required"}})
    elif method in ("session/new", "session/load"):
        if method == "session/load":
            update({"sessionUpdate": "user_message_chunk", "content": {"type": "text", "text": "ear"}})
            update({"sessionUpdate": "user_message_chunk", "content": {"type": "text", "text": "lier"}})
            update({"sessionUpdate": "tool_call", "toolCallId": "old-edit", "title": "Edit", "kind": "edit", "status": "completed",
                    "content": [{"type": "diff", "path": os.path.join(HERE, "Old.kt"), "oldText": "a", "newText": "b"}]})
            update({"sessionUpdate": "agent_message_chunk", "content": {"type": "text", "text": "replayed"}})
        modes = {"currentModeId": "agent", "availableModes": [{"id": "agent", "name": "Agent"}, {"id": "plan", "name": "Plan"}, {"id": "ask", "name": "Ask"}]}
        models = {"currentModelId": "default[]", "availableModels": [{"modelId": "default[]", "name": "Auto"}, {"modelId": "fast[]", "name": "Fast"}]}
        respond(rid, {"sessionId": SESSION, "modes": modes, "models": models} if method == "session/new" else {"modes": modes, "models": models})
    elif method == "session/set_mode":
        update({"sessionUpdate": "current_mode_update", "currentModeId": params.get("modeId")})
        respond(rid, {})
    elif method in ("session/set_model", "session/set_config_option"):
        respond(rid, {})
    elif method == "session/list":
        respond(rid, {"sessions": [
            {"sessionId": "fake-1", "cwd": params.get("cwd"), "title": "Fix the typo", "updatedAt": "2026-12-01T11:59:29Z"},
            {"sessionId": "elsewhere", "cwd": "/somewhere/else", "title": "Other project", "updatedAt": "2026-12-01T12:00:00Z"}]})
    elif method == "session/prompt":
        text = "".join(block.get("text", "") for block in params.get("prompt", []) if block.get("type") == "text")
        prompts[0] += 1
        if cursors[0] and prompts[0] > 1:
            update({"sessionUpdate": "cursor_update", "cursorId": f"before:turn-{prompts[0]}", "capabilities": {"fork": {}},
                    "anchor": {"type": "agent_message", "messageId": f"msg-{prompts[0] - 1}", "position": "after"}})
        threading.Thread(target=prompt, args=(rid, text), daemon=True).start()
    elif method == "session/cancel":
        while held:
            end(held.pop(), "cancelled")
    elif rid is not None:
        send({"jsonrpc": "2.0", "id": rid, "error": {"code": -32601, "message": "Method not found: " + method}})
