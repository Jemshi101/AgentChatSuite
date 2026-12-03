# Agent Chat Suite — plan

Agent Chat Suite brings Claude Chat Suite's features to several coding agents, each driven through its own CLI.
It is a separate product: Claude Chat Suite keeps its own repository and releases, and nothing is shared at build
time.

## Agents and transports

| Agent | Transport | Command | Notes |
|---|---|---|---|
| Claude Code | Native stream-json with stdio control requests | `claude -p --input-format stream-json --output-format stream-json …` | Richest: effort, compaction, forking, plan mode. See `PROTOCOL.md`. |
| Cursor | ACP (JSON-RPC 2.0 over stdio) | `agent acp` | Also has `agent -p --output-format stream-json`. |
| GitHub Copilot | ACP | `copilot --acp` | Public preview; tolerate unknown fields. Recorded signed in and in the picker (`CopilotProfile`: modes by URL id, never Autopilot; review from its partial edit diffs; plans written to its session's `plan.md`; MCP in `~/.copilot/mcp-config.json` and `.github/mcp.json`). |
| Antigravity | ACP | `agy acp` (`--login` signs in) | Antigravity CLI 1.5.0+. The `agy` that ships with the Antigravity editor (v1.107 here) is the editor launcher, not the agent CLI: detect it and reject it. |
| OpenAI Codex | ACP through the `codex-acp` adapter | `codex-acp` (`npm install -g @agentclientprotocol/codex-acp`) | Recorded signed in and in the picker (`CodexProfile`: sandbox modes, plans through `collaboration_mode`, review from its apply_patch snippets, MCP through `codex mcp`). The Codex CLI has no ACP mode of its own; the adapter (agentclientprotocol/codex-acp, formerly zed-industries/codex-acp) runs `codex app-server` and translates. Fallback: talk to `codex app-server` (Codex's own JSON-RPC over stdio) directly. |

Four of the five speak ACP (Codex through its adapter), so one ACP client covers them; Claude keeps its native adapter.

## Architecture

Packages, with the boundary enforced by `AgentBoundaryTest` (one Gradle module; splitting it later moves the
packages as they are):

- `agent`: the agent API: `AgentBackend`, `AgentSession`, `AgentEvent`, `OneShot`, `AgentSignIn`, and the types they
  carry (`PermissionMode`, `ModelOption`, `SlashCommand`, `SessionInfo`, MCP, rules and command folders). Imports
  nothing from the rest of the plugin.
- `agent.acp`: the ACP client and the agent profiles (`CursorProfile`, `AntigravityProfile`, `CodexProfile`,
  `CopilotProfile`). Imports only `agent`.
- `cli`: the Claude Code adapter (`ClaudeBackend`, `ClaudeSession`, `ClaudeEventTranslator`) and Claude's files.
- `backends`: `AgentBackends`, the list of agents.
- `ui`, `settings`, `review`, `plan`, … : the plugin, importing the `agent` types directly.

```kotlin
interface AgentBackend {
  val id: AgentId; val capabilities: AgentCapabilities
  fun locate(): CliInstall?                 // path, version, auth status
  fun startSession(workDir: String, resume: SessionRef?, listener: AgentListener): AgentSession
  fun oneShot(prompt: String, model: String?): String   // Edit with…, Apply, commit message
  val history: HistoryProvider?; val rules: RulesProvider?
  val commands: CommandProvider?; val mcp: McpProvider?; val auth: AuthProvider?
}

interface AgentSession {
  fun send(text: String, images: List<Image>); fun interrupt(); fun answerPermission(id: String, decision: Decision)
  fun setMode(mode: String); fun setModel(model: String); fun setEffort(level: String?)
}

sealed interface AgentEvent  // TextDelta, ThinkingDelta, ToolCall(kind), ToolUpdate, ToolResult(diff?),
                             // PermissionRequest, TodoUpdate, PlanReady, Usage, CommandsChanged, ModeChanged,
                             // Compacted, TurnEnd, Error
```

`ChatEventReducer` consumes `AgentEvent` instead of Claude's raw JSON; the Claude parsing moves into
`agent-claude` as a translator. `AgentCapabilities` hides or greys out what an agent can't do.

The ACP client implements the client side of `fs/read_text_file`, `fs/write_text_file` and `terminal/*`, so agents
that use them write through the IDE. Cursor and Antigravity don't (see `PROTOCOL-acp.md`): they write files and
run commands themselves, so review baselines come from the whole-file `diff` content of their completed edit tool
calls, and open editors are refreshed from disk when an edit completes.

## Feature mapping

| Feature | Claude | ACP agents (Cursor, Copilot, Antigravity, Codex) |
|---|---|---|
| Chat, streaming, tool cards, stop | native | `session/update`, `session/cancel` |
| Permission prompts | `can_use_tool` control request | `session/request_permission` |
| Change review, checkpoints | CLI's original file in the tool result | `diff` tool content: whole-file (Cursor, Antigravity), snippets when the edit starts (Codex), or lines around the change put back into the file (Copilot); else intercepted `fs/write_text_file` |
| Plan / Ask / Debug / Auto modes | as today | ACP session modes where offered (Cursor: `agent`, `plan`, `ask`, plans arrive as `cursor/create_plan`; Antigravity: `default`, `accept-edits`, `auto`, `plan`, the plan is its `implementation_plan.md` edit and approval is a chat reply; Codex: sandbox modes plus `collaboration_mode`, plans as an "Implement this plan?" permission; Copilot: `#agent`, `#plan`, the plan is its session's `plan.md`), else plugin-side gate plus prompt |
| Effort | as today | Antigravity's `thought_level` and Codex's `reasoning_effort` config options; Cursor's model ids; none for Copilot |
| Edit an earlier message | `--resume-session-at … --fork-session` | Codex's `session/fork` at the message cursor; hidden for the others |
| Context ring | as today | `usage_update` (Antigravity, Codex, Copilot) |
| History | `~/.claude/projects` transcripts | `session/list` (filtered by `cwd` in the plugin) / `session/load` / `session/resume` where offered, else the plugin's own store |
| Rules and memory | `CLAUDE.md`, memory | `AGENTS.md` (also Codex's), `.cursor/rules`, `.github/copilot-instructions.md`, Antigravity rules |
| Commands | `.claude/commands` | `.cursor/commands`; Copilot's, Antigravity's and Codex's are skills, not listed |
| MCP servers page | `claude mcp` | each agent's MCP config file; Codex's through `codex mcp` (`~/.codex/config.toml`) |
| Sign-in | `claude auth login` | `agent login`, `copilot login`, `agy acp --login`, `codex login` |
| Edit with…, Apply, commit message, Fix | `claude -p` | each CLI's print mode (Codex: `codex exec`), or a tool-less ACP session |

Agent-independent, stays in `core`: Mermaid, voice, notifications, Logcat/console actions, paste chips, context
ring (when usage is reported), keymap bridging.

## Phases

| Phase | Work | Done when |
|---|---|---|
| 0. Setup and spike | Repository with its own identity (done). Cursor, Antigravity, Codex and Copilot recorded (done). Install the Cursor, Copilot, Antigravity and Codex CLIs (Codex with the `codex-acp` adapter); record real ACP sessions into `docs/PROTOCOL-acp.md`; for Codex, also record a `codex app-server` session and decide between the adapter and talking to it directly; confirm the feature mapping; try Android Studio's own agent window (Rabbit 2) and note what it already covers. | Protocol notes written, mapping confirmed, Codex transport chosen |
| 1. Refactor | Package rename (done). `AgentEvent` (done: `ChatEventReducer` applies only `AgentEvent`s; `ClaudeEventTranslator` turns stream-json into them). `AgentBackend` / `AgentSession` (done: `ChatPanel` talks to an `AgentSession` from `ClaudeBackend` and receives `AgentEvent`s; MCP control is the optional `McpControl`). The agent boundary (done: packages and `AgentBoundaryTest` instead of Gradle modules) | All tests pass; Claude chats behave as in Claude Chat Suite 2.53.1 |
| 2. ACP client + Cursor | ACP client, client-side fs/terminal, review via `fs/write`, Cursor profile. Started: `agent/acp` has the connection, translator, session and the Cursor and Antigravity profiles (review from `diff` content, permissions, modes, effort, both plan flows); `AcpSessionTest` covers it against a fake agent and `AcpLiveTest` against the real CLIs (`-Pagentchat.liveAcp=cursor,antigravity`); Settings → New Chats → Agent picks the agent for new chats (`./gradlew runIde -Pagent=cursor` overrides it); each agent's own models fill the model picker, with Antigravity's thinking levels as effort. History: each agent's `session/list` (this project's chats only) fills the history and recent chats, and a past chat reopens with `session/load`, replayed into the chat without its old edits going to review; ACP chats can be renamed (the plugin keeps the name, `ChatTitles`, as the agents can't rename one) but not deleted from the chat. Sign-in: an agent that isn't signed in gets its own sign-in card (`agent login`, `agy acp --login` with the code pasted in the card), which sends the message again. The MCP Servers, Commands and Rules & Memory pages have an agent selector: Cursor's `mcp.json`, `.cursor/commands`, `AGENTS.md` and `.cursor/rules`; Antigravity's `~/.gemini/config/mcp_config.json` and `GEMINI.md` / `AGENTS.md` (its commands are skills, not listed). Checked in Android Studio with both agents (runIde, `-Pagent`, a test script). Edit with…, Apply and commit messages use the agent for new chats through its print mode (`OneShot`: `claude -p` without tools, `agent -p --mode ask`, `agy -p=…` in its asking mode). Still to do: client-side terminal, when an agent that asks for it is recorded | Chat, permissions, review and modes work with Cursor |
| 3. Copilot, Antigravity and Codex | Their profiles, sign-in, rules, commands and MCP providers. All three done (live tests pass, checked in Android Studio) | Same as phase 2 for all three |
| 4. Agent UI | Agent picker per chat (done: a chip in the message box, until the chat starts; the choice sticks for new chats), per-agent settings pages (done: agent selector on MCP, Commands, Rules), installed agents (done: the picker marks agents whose CLI isn't found and gives the install command; the welcome screen says so for the chat's own agent) | Every row of the mapping works or is hidden |
| 5. Release | Icon, screenshots, Marketplace listing, Windows checks. Done: the plugin's own violet (icon, accents, headings) instead of Claude's orange; listing text and 0.1.0 notes for the five agents; screenshots redrawn across the agents (`AGENTCHAT_SCREENSHOTS=1`); Windows PATH lookup tries `.exe` / `.cmd` / `.bat`. Still to do: try Cursor and Antigravity on Windows (their install locations there), sign and upload (needs the signing certificate and a Marketplace token in the environment) | `verifyPlugin` reports Compatible; first upload made |

## Testing

- A fake ACP agent beside the existing fake `claude` (`src/test/resources/fake-cli`); `ChatPanelFlowTest` runs
  against each backend.
- Recorded protocol fixtures per agent, replayed through the translators.
- A capability-matrix test: every feature is either working or hidden for each agent.

## Risks

1. Copilot's ACP is in preview and may change.
2. Some features stay Claude-only (effort, compaction events, forking at a message); the UI must hide them cleanly.
3. Android Studio Rabbit 2 already hosts ACP agents in its own window; the plugin's value is the Cursor-style
   workflow on top (review, plans, modes, checkpoints, Edit with…, Logcat actions, per-agent settings).
4. Antigravity's ACP docs mention a different launch for Android Studio; check which applies to a JetBrains plugin.
   Its sign-in reads the code from stdin, so the plugin has to drive it through a pipe.
5. Cursor's plans, questions and to-dos are its own `cursor/*` extensions, undocumented now that its ACP page
   redirects to Grok Build's docs; the recordings are the reference and may need redoing as the CLI changes.
6. Codex's ACP comes from a community adapter, not OpenAI, and must keep up with `codex app-server`; if it lags,
   switch Codex to a direct `codex app-server` client.

## Still named for Claude

Shared code is renamed: `AgentChatSettings`, `AgentChatConfigurable`, `AgentChatToolWindowFactory`,
`FixWithAgentIntention`, `AgentTask`, the `*WithAgentAction` and `*AgentChangeAction` classes, the
`agentchat-*.xml` descriptors, the `agentChat*.svg` icons and the `agentchat.dev.*` / `agentchat.plansDir`
properties. Generic UI text says "the agent".

Left as Claude on purpose, because it is the Claude adapter and moves to `agent-claude`:

- `ClaudeCli`, `ClaudeSession`, `ClaudeEventTranslator`, `ClaudeSettingsFiles` / `ClaudeSettings`,
  `ClaudeCodeSettingsConfigurable`, and the test fake `fake_claude.py`.
- Text about Claude-only things: the Claude CLI path, sign-in, effort, compaction, `CLAUDE.md`, the Rules & Memory,
  Commands and MCP pages (still backed by Claude Code's files).

Many code comments still say "Claude" where they mean the agent; they are updated as each file moves behind
`AgentEvent`.
