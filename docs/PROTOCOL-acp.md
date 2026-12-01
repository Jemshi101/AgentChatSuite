# ACP agents: what they actually send

Notes from recorded sessions (`tools/acp_record.py`) with each agent's ACP server, against a one-file Kotlin project.
ACP is JSON-RPC 2.0, one message per line on stdio. This file records how each agent uses it, not the spec.

## Cursor (`agent acp`)

Recorded 2026-12-01 with Cursor Agent CLI 2026.12.01-2cce722, signed in with a team account.

### Start-up

`initialize` → protocol 1, no `agentInfo`, and:

```json
{"loadSession": true, "mcpCapabilities": {"http": true, "sse": true},
 "promptCapabilities": {"audio": false, "embeddedContext": false, "image": true},
 "sessionCapabilities": {"list": {}}}
```

`authMethods`: one, `cursor_login` ("Run 'agent login' first"). With a logged-in CLI, no `authenticate` call was
needed. `agent status` prints the account.

`session/new` returns:

- `modes`: `agent` (current), `plan` ("Read-only mode for planning"), `ask` ("no edits or command execution").
- `models`: `currentModelId: "default[]"` (Auto) and about 30 models across vendors. A model id carries its options
  in brackets, e.g. `claude-opus-5-5[context=300k,effort=medium,fast=false]`, so there is no separate effort
  setting; effort is part of the model id.

Then, without being asked: `available_commands_update` (the user's and global `/` commands, name and description)
and `session_info_update` with a generated chat `title`.

### A turn

`session/prompt` → `session/update` notifications, then the response `{"stopReason": "end_turn"}`.

| Update | Use |
|---|---|
| `agent_message_chunk` | reply text, streamed in small chunks |
| `agent_thought_chunk` | reasoning, streamed |
| `tool_call` | `toolCallId`, `title`, `kind` (`search`, `read`, `edit`, `execute`, `other`), `status: pending`, `rawInput`, `locations` |
| `tool_call_update` | the same id: a better `title` and `rawInput` once known, then `in_progress`, then `completed` with `content` or `rawOutput` |
| `plan` | `entries` with `content`, `priority`, `status`: the plan's to-dos |
| `current_mode_update` | `currentModeId`, after `session/set_mode` |

Tool call ids contain a newline (`"call-…-0\nfc_…_0"`): treat them as opaque strings.

- **Edit**: the final `tool_call_update` has `content: [{"type": "diff", "path", "oldText", "newText"}]` with the
  whole file before and after. That is the review baseline.
- **Execute**: `rawInput: {"command"}`, and on completion `rawOutput: {"exitCode", "stdout", "stderr"}`.
- **Read / Find**: `rawInput` has `path` or `pattern`; Find's `rawOutput` has `totalFiles`, `truncated`.

### Files and commands: Cursor does them itself

Although the client offered `fs.readTextFile`, `fs.writeTextFile` and `terminal`, Cursor never called `fs/*` or
`terminal/*`: it read and wrote the files and ran commands in its own process. So:

- The plugin can't intercept or veto a write. Review works from the `diff` content after the fact, as with
  Claude (whose tool results carry the original file).
- Open editors must be refreshed from disk when an edit completes.

### Permissions

Cursor asks only for what its own rules don't allow. `~/.cursor/cli-config.json` had `"approvalMode": "allowlist"`
and `"permissions": {"allow": ["Shell(ls)"], "deny": []}`: `ls` ran without asking, and so did file edits in
Agent mode. `echo hi > note.txt` asked:

```json
{"method": "session/request_permission", "params": {"sessionId": "…",
  "toolCall": {"toolCallId": "…", "title": "`echo hi > note.txt`", "kind": "execute", "status": "pending",
    "content": [{"type": "content", "content": {"type": "text", "text": "Not in allowlist: echo"}}]},
  "options": [{"optionId": "allow-once", "name": "Allow once", "kind": "allow_once"},
              {"optionId": "allow-always", "name": "Allow always", "kind": "allow_always"},
              {"optionId": "reject-once", "name": "Reject", "kind": "reject_once"}]}}
```

The answer `{"outcome": {"outcome": "selected", "optionId": "reject-once"}}` made the agent stop and say so. The
request comes with `"id": 0`, as do all of Cursor's requests to the client: ids are per direction.

### Modes

`session/set_mode {"modeId": "ask"}`: asked to fix the typo, Cursor found it, quoted the line and said it can't
edit in Ask mode. The file was untouched. So Ask mode needs no plugin-side gate for Cursor.

`session/set_mode {"modeId": "plan"}`: Cursor searched and read, then called its `createPlan` tool, which shows as a
tool call (`kind: other`, `rawInput._toolName: "createPlan"`, then `name` and the plan markdown), a `plan` update
with the to-dos, and this **blocking request** (Cursor's extension, not in ACP):

```json
{"id": 0, "method": "cursor/create_plan", "params": {"toolCallId": "…", "name": "Add farewell function",
  "overview": "…one paragraph…", "plan": "# Add farewell(name) to Greeting.kt\n…markdown…",
  "todos": [{"id": "add-farewell", "content": "…", "status": "pending"}], "isProject": false, "phases": []}}
```

The plan is also written to `~/.cursor/plans/<name>-<session id prefix>.plan.md` (shown as
`Plan saved to file:///…` in the tool call's content).

| Reply | Result |
|---|---|
| `{"outcome": {"outcome": "accepted"}}` | plan saved, turn ends (`end_turn`). Cursor doesn't start building: the client switches to `agent` and asks it to build the plan, as the plugin's **Build** already does for Claude. |
| `{"outcome": {"outcome": "rejected"}}` | turn ends with "Plan was rejected. What should change…?" |
| JSON-RPC error (method not found) | plan saved anyway, turn ends |

Other Cursor extensions reported elsewhere, not seen in these recordings: `cursor/ask_question` (blocking),
`cursor/update_todos`, `cursor/task`, `cursor/generate_image` (notices that still carry an id; answer `{}`).

### History

`session/list {"cwd"}` → `{"sessions": [{"sessionId", "cwd", "title", "updatedAt"}]}`.

`session/load {"sessionId", "cwd", "mcpServers"}` replays the chat as `session/update`s
(`user_message_chunk`, `agent_message_chunk`, `agent_thought_chunk`, `tool_call`, `tool_call_update`) before
returning `modes` and `models`, and the agent remembers it: asked what it changed earlier, it named the typo fix.

### Documentation

`cursor.com/docs/cli/acp` now redirects to `docs.grok.com/build/cli/headless-scripting#acp`, which documents a
different CLI (`grok agent stdio`) and none of the above. These notes come from the recordings.

## Antigravity (`agy acp`)

CLI 1.5.21 from `antigravity.google/cli/install.sh`, installed to `~/.local/bin/agy`. The Antigravity editor's own
`agy` (`~/.antigravity/antigravity/bin/agy`) comes first on PATH here and is not the agent CLI, so the plugin must
find `~/.local/bin/agy` and check that `agy acp --help` works.

`initialize` → `agentInfo: {"name": "Antigravity ACP Server", "version": "1.5.21"}` and:

```json
{"loadSession": true,
 "promptCapabilities": {"image": true, "audio": false, "embeddedContext": true},
 "sessionCapabilities": {"resume": {}, "close": {}, "load": {}, "list": {}, "additionalDirectories": {}},
 "auth": {"logout": {}},
 "_meta": {"antigravity": {"tier": true, "systemPrompt": {"append": true}}}}
```

(Capabilities are also repeated in snake_case.) `authMethods`: `oauth-personal` (Google account), `oauth-business`
(Gemini Enterprise), `gemini-api-key`, `agent-platform` (ADC). Not signed in, `session/new` fails with
`{"code": -32000, "message": "Authentication required"}`; `agy acp --login` signs in.

Sessions not recorded yet: waiting for sign-in.

## Copilot and Codex

Installed (Copilot CLI 1.0.117, `copilot --acp`; Codex CLI 0.172.0 with `codex-acp`), not signed in or recorded yet.
