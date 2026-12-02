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

`initialize` without `clientInfo.version` fails with "Invalid params".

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
`{"code": -32000, "message": "Authentication required"}`.

### Sign-in

`agy acp --login` prints a Google sign-in link, then waits on stdin for the authorization code (or the address of
the page the browser lands on) and prints `Logged in as <account>`. Each run has its own PKCE challenge, so the code
only works for the process that printed the link. The plugin can run it with a pipe, show the link, and ask for the
code in a dialog.

Recorded 2026-12-01 with CLI 1.5.21, signed in with a personal Google account.

### Start-up

`session/new` returns:

- `modes`: `default` ("Ask before edits and commands"), `accept-edits`, `auto` ("Approve edits and safe commands;
  ask before irreversible actions"), `plan`.
- `models`: 20 ids that combine model and thinking level (`gemini-4-neon-high`, `claude-opus-5-5-medium`, …),
  current `gemini-4-neon-high`.
- `configOptions`, the same choices split up: `model` (8 models), `thought_level` (`low`, `medium`, `high`,
  `xhigh` "Extra") and `mode`. `session/set_config_option {"configId": "thought_level", "value": "low"}` works and
  is answered with a `config_option_update` carrying all options. This is the effort setting.

Then, without being asked: `available_commands_update` (its own `/goal`, `/compact`, `/plan`, `/browser`, … plus
skills), `usage_update` and `session_info_update` with a title.

### A turn

The same updates as Cursor (`agent_message_chunk`, `agent_thought_chunk`, `tool_call`, `tool_call_update`), plus:

| Update / field | Use |
|---|---|
| `usage_update` `{"used", "size"}` | context used and window size (1,048,576): the context ring |
| `session/prompt` result `usage` | `inputTokens`, `outputTokens`, `cachedReadTokens`, `cachedWriteTokens`, `thoughtTokens`, `totalTokens` |
| tool `name` and `args` | Antigravity's own tool name (`run_command`, `read_file`, `edit_file`, `write_file`, `update_steps`) beside the ACP `kind` |

No `plan` updates. To-dos come as an `update_steps` tool call (`kind: other`) whose `rawInput.steps` is
`[{"title", "status"}]`, sent again as each step changes.

- **Edit**: the permission request carries a `diff` of just the replaced lines (`Target` → `Replacement`). The
  completed `tool_call_update` carries a `diff` with the whole file before and after, as Cursor's does.
- **Execute**: `rawInput.CommandLine`. On completion `rawOutput: {"output", "exit_code"}`, where `output` begins with
  `Created At` / `Completed At` / `Command exited with code N` lines before the command's output.
- **Read**: `rawOutput` is the numbered file text.

Like Cursor, it never called `fs/*` or `terminal/*`: it reads, writes and runs commands itself.

### Permissions

In `default` mode it asks before every command and every edit in the project (reads and its own `brain` folder
don't ask). Options are just `allow` (`allow_once`) and `deny` (`reject_once`); there's no "always". Its request
ids are strings (`"1"`, `"2"`, …). The `toolCall` in the request is a full `tool_call` update, including the
`diff`.

Denied, the tool call ends `failed` with `rawOutput` "permission check failed for write_file … user denied
permission … Do not attempt to circumvent this denial…", the file is untouched, and the turn ends with no reply text.

### Plan mode

`session/set_mode {"modeId": "plan"}` (answered with `current_mode_update`). Asked to add a function, it explored
(asking before each command), then wrote `~/.gemini/antigravity-cli/brain/<session id>/implementation_plan.md` with
its `write_file` tool. That arrives as an ordinary edit tool call whose `diff` holds the whole plan; it didn't ask
permission. It then asked its questions in the reply and ended the turn: approval is a chat message, not a request.
There are no Antigravity extension methods in any recording.

Build: `session/set_mode default`, then "Approved as proposed. Build the plan." It edited the file (asking first),
compiled and ran it, kept `update_steps` current, and wrote `walkthrough.md` beside the plan. So the plugin shows
the `implementation_plan.md` edit as the plan card, and **Build** switches mode and sends the approval prompt.

### History

`session/list {"cwd"}` returned sessions from **all** folders (`sessionId`, `cwd`, `title`, `updatedAt`): the plugin
must filter by `cwd`. `session/load` replays the chat (`user_message_chunk`, tool calls, replies) and the agent
remembers it.

Logs: `~/.gemini/antigravity-cli/log/acp-*.log`.

## GitHub Copilot (`copilot --acp`)

CLI 1.0.117 (Homebrew/npm, `/opt/homebrew/bin/copilot`). The command is `copilot --acp`; there's no `--stdio` flag.
First recorded signed out, then signed in with CLI access (below).

`initialize` → `agentInfo: {"name": "Copilot", "title": "Copilot", "version": "1.0.117"}` and:

```json
{"auth": {"logout": {}}, "loadSession": true, "mcpCapabilities": {"http": true, "sse": true},
 "promptCapabilities": {"image": true, "audio": false, "embeddedContext": true},
 "sessionCapabilities": {"close": {}, "list": {}}}
```

`authMethods`: one, `copilot-login` ("Run `copilot login` in the terminal"), with
`_meta["terminal-auth"]: {"command": "<the CLI's binary>", "args": ["login"]}`. Not signed in, `session/new` fails
with `{"code": -32000, "message": "Authentication required"}`, as Antigravity's does.

From the CLI's help and its `instruction` / `mcp` commands:

- **Sign-in**: `copilot login` opens the browser and catches the result on a local callback (a device code only on
  remote machines), so nothing is pasted back. Tokens from `COPILOT_GITHUB_TOKEN`, `GH_TOKEN` or `GITHUB_TOKEN`
  count too.
- **MCP servers**: `~/.copilot/mcp-config.json`, and in a project `.mcp.json` or `.github/mcp.json`. `copilot mcp add`
  writes `{"type": "local" | "http" | "sse", "tools": ["*"], "command", "args", "env"}` or `{…, "url", "headers"}`;
  entries without `type` and `tools` read as `local` / `http` with all tools.
- **Instructions** (`copilot instruction list`): personal `~/.copilot/copilot-instructions.md` and
  `~/.copilot/instructions/*.instructions.md`; in the repository `.github/copilot-instructions.md`, `AGENTS.md`,
  `CLAUDE.md`, `GEMINI.md` and `.github/instructions/*.instructions.md`; `AGENTS.md` in the working folder.
- **Commands**: skills (`SKILL.md` folders in `.github/skills`, `.agents/skills`, `.claude/skills`,
  `~/.copilot/skills`), no command files.
- **Print mode**: `copilot -p <prompt>`, `--output-format text | json` (JSONL); without allow rules its
  non-interactive mode denies tools. `--mode interactive | plan | autopilot`, `--model`, `--reasoning-effort`.

Signed in (2026-12-02) with an account that has no Copilot CLI access, `session/new` sends
`available_commands_update` (`/permissions default|assisted|allow-all`, `/autopilot`, `/compact`, `/context`, …) and a
"Connected Connectors could not be loaded" message, then fails with `-32603`
"403 unauthorized: not authorized to use this Copilot feature" (`data.category: "permission_denied"`): the account needs
a Copilot plan, or its organization's policy has the CLI off.

With CLI access (recorded 2026-12-02 with `tools/acp_record.py`):

- **Session**: `session/new` returns `modes` and the same as `configOptions`: `mode` (ids are URLs,
  `https://agentclientprotocol.com/protocol/session-modes#agent`, `#plan`, `#autopilot`), `model` (this account offers
  only `auto`) and `allow_all` (`off`, `auto`, `on`). Then `available_commands_update`, `session_info_update` and
  `usage_update` (context use) arrive. Request ids are numbers.
- **Modes**: `CopilotProfile` uses `#agent` and `#plan`, never `#autopilot`, which runs everything without asking; the
  plugin answers for its own auto modes.
- **Edits**: Copilot edits with `apply_patch` and asks first: `session/request_permission` "Update file", options
  `allow_once`, `allow_always`, `reject_once`, `rawInput: {fileName, diff}` (a git unified diff, with no `diff`
  content; the translator puts its hunks into the file so the card's **Review changes** shows it). The completed call's
  `diff` content holds only the lines around the change, not the whole file, so the translator puts `newText` back to
  `oldText` in the file as it is now to get the review baseline (a `diff` whose `newText` is the whole file, as
  Cursor's and Antigravity's, is taken as it is).
- **Commands**: an `execute` call's text ends with `<shellId: N completed with exit code X>`, and `rawOutput` has
  `{contents: [{type: "shell_exit", exitCode}]}`; the suffix is dropped and the exit code kept.
- **Plan mode**: Copilot writes its plan to `~/.copilot/session-state/<session>/plan.md` with `apply_patch` (no
  permission asked), sends the to-dos as ACP `plan` updates, and ends the turn with a chat message ("Plan saved to
  plan.md…"). There's no plan request: as with Antigravity, the plugin shows the file as a plan card when the turn
  ends, read from disk since a revised plan's `diff` is only a window.
- **Print mode** (Edit with…, Apply, commit messages): `copilot -p <prompt>` read as plain text.

## OpenAI Codex (`codex-acp`)

Codex CLI 0.172.0 and the community adapter `@agentclientprotocol/codex-acp` 2.12.1 (npm; it runs
`codex app-server`). Recorded 2026-12-02, signed in with ChatGPT. `codex-acp` takes no arguments; `--help` starts the
server too.

`initialize` → `agentInfo: {"name": "@agentclientprotocol/codex-acp", "title": "Codex", "version": "2.12.1"}` and:

```json
{"auth": {"logout": {}, "status": {}}, "providers": {}, "loadSession": true,
 "promptCapabilities": {"embeddedContext": true, "image": true},
 "sessionCapabilities": {"resume": {}, "list": {}, "close": {}, "delete": {}, "fork": {}, "options": {}, "title": {},
                         "additionalDirectories": {}, "systemPrompt": {}},
 "mcpCapabilities": {"acp": true, "http": true, "sse": false}, "_meta": {"authStatus": {}}}
```

plus `_meta.steering.supported: true` (messages while it works). `authMethods`: `api-key` (OpenAI) and `chat-gpt`.
Not signed in, `session/new` fails with `{"code": -32000, "message": "Authentication required"}`.

**Going back to a message.** A client that adds `"session": {"cursors": {}}` to its `clientCapabilities` gets, as
each message's turn starts (from the second message on), `{"sessionUpdate": "cursor_update", "cursorId":
"before:<turn id>", "capabilities": {"fork": {}}, "anchor": {"type": "agent_message", "messageId", "position":
"after"}}`. `session/fork {"sessionId", "cwd", "mcpServers", "cursorId"}` returns a new session that ends just before
that message (asked "what did I ask you?" after forking at the third of three messages, it named the first two).
The chat's Edit and Retry use it; a reopened chat's earlier messages have no cursor. (`_session/rewind`, which cuts
the same session, needs a JetBrains-specific capability; not used. `session/set_title` would rename chats; not used
yet.)

### Start-up

`session/new` takes `systemPrompt: {"mode": "append", "content": [text blocks]}` (the adapter rejects any other
shape) and returns:

- `modes`, which are sandboxes: `read-only` ("Requires approval to edit files"; in practice it refused to edit,
  saying the workspace is read-only, and asked nothing), `workspace-write` (edits the workspace freely), `agent`
  ("Auto review": asks only for actions it judges unsafe; the default) and `agent-full-access`.
- `models`: ids that combine model and effort (`gpt-6-luna[medium]`), current `gpt-6-luna[medium]`.
- `configOptions`: `model` (3), `reasoning_effort` (`low` … `max`, category `thought_level`), `mode`, and
  `collaboration_mode` (`default` | `plan`): plan mode is this option, not a mode.

Then `_auth/status_update` and `auth/status_update` notifications (the account's label and plan).

### A turn

- **Commands**: `tool_call` `kind: execute`, `rawInput: {"command", "cwd"}`, `content: [{"type": "terminal",
  "terminalId"}]` (its own terminal, not the client's); the output comes in the update's
  `_meta.terminal_output_delta.data` and the exit in `_meta.terminal_exit.exit_code` (or `rawOutput.exit_code`).
- **Edits**: `apply_patch` sends `kind: edit`, "Editing files", with **snippet** `diff`s when it starts
  (`oldText`/`newText` of the changed lines, `_meta.kind: "update" | "add" | "delete"`), and nothing when it
  completes. The plugin puts each snippet's `oldText` back in place of its `newText` in the edited file to get the
  file as it was. Small fixes it often makes with `sed` or `python` instead, which can't be reviewed; the plugin's
  system prompt asks it to edit with apply_patch, which it then did.
- **Permissions**: none asked in `agent` mode, for edits, `rm` or redirection.
- **Plans**: with `collaboration_mode: plan` it explores, writes the plan in its reply, then sends
  `session/request_permission` with `toolCall: {"kind": "switch_mode", "title": "Implement this plan?",
  "rawInput": {"plan": "<markdown>"}}` and options `implement_plan` (allow_once) / `revise_plan` (reject_once).
  Allowed, it switches `collaboration_mode` back to `default` and builds in the same turn.
- `session/prompt`'s result has `usage` and `_meta.quota`.

### History

`session/list {"cwd"}` matches the **resolved** path: a session started in `/var/folders/…` is listed for
`/private/var/folders/…` only. `session/load` replays the chat. A session open in one client can't be loaded in
another ("This Codex session is in use by another Codex client").

From the codex CLI:

- **Sign-in**: `codex login` (ChatGPT in the browser; `--device-auth`, or `--with-api-key` from stdin);
  `codex login status` prints "Logged in using …" or "Not logged in".
- **MCP servers**: `~/.codex/config.toml` (TOML), changed with `codex mcp add | remove`; `codex mcp list --json`
  gives `[{"name", "enabled", "transport": {"type": "stdio", "command", "args", "env"} |
  {"type": "streamable_http", "url", "bearer_token_env_var", "http_headers"}, "auth_status"}]`. `add` takes `--env`,
  `--url` and `--bearer-token-env-var`, no other headers. Servers are global ("Added global MCP server").
- **Instructions**: AGENTS.md (or AGENTS.override.md) from the repository root down to the working folder, and
  `~/.codex/AGENTS.md`, per Codex's documentation; not yet checked here.
- **Commands**: skills (`~/.codex/skills`), no command files.
- **Print mode**: `codex exec [-|PROMPT]` reads the prompt from stdin, `--sandbox read-only`, `--ephemeral`,
  `--json` for JSONL events, `-o` for the last message. Its stdout is only the final message; progress goes to
  stderr.

## Across agents so far

| | Cursor | Antigravity | Codex | Copilot |
|---|---|---|---|---|
| Writes files and runs commands | itself | itself | itself | itself |
| Review baseline | whole-file `diff` on the completed edit | the same | snippet `diff`s when the edit starts | partial `diff` on the completed edit, put back into the file |
| Asks before edits | no (allowlist) | yes, in `default` mode | no (sandbox modes) | yes, in `#agent` mode |
| Permission options | once, always, reject | allow, deny | allow once, reject once | once, always, reject |
| Modes | `agent`, `plan`, `ask` | `default`, `accept-edits`, `auto`, `plan` | `read-only`, `workspace-write`, `agent`, `agent-full-access` | `…#agent`, `…#plan`, `…#autopilot` |
| Effort | inside the model id | `thought_level` config option | `reasoning_effort` config option | not offered |
| Plan approval | `cursor/create_plan` request | chat reply after `implementation_plan.md` | "Implement this plan?" permission request | chat reply after its session's `plan.md` |
| To-dos | ACP `plan` updates | `update_steps` tool call | not seen | ACP `plan` updates |
| Context usage | not reported | `usage_update` | `usage_update` | `usage_update` |
| Request ids | numbers, starting at 0 | strings | numbers | numbers |
| `session/list` | filtered by `cwd` | every folder | filtered by the resolved `cwd` | filtered by `cwd` (live test) |
