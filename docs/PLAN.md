# Agent Chat Suite — plan

Agent Chat Suite brings Claude Chat Suite's features to several coding agents, each driven through its own CLI.
It is a separate product: Claude Chat Suite keeps its own repository and releases, and nothing is shared at build
time.

## Agents and transports

| Agent | Transport | Command | Notes |
|---|---|---|---|
| Claude Code | Native stream-json with stdio control requests | `claude -p --input-format stream-json --output-format stream-json …` | Richest: effort, compaction, forking, plan mode. See `PROTOCOL.md`. |
| Cursor | ACP (JSON-RPC 2.0 over stdio) | `agent acp` | Also has `agent -p --output-format stream-json`. |
| GitHub Copilot | ACP | `copilot --acp --stdio` | Public preview; tolerate unknown fields. |
| Antigravity | ACP | `agy acp` (`--login` signs in) | Antigravity CLI 1.5.0+. The `agy` that ships with the Antigravity editor (v1.107 here) is the editor launcher, not the agent CLI: detect it and reject it. |

Three of the four speak ACP, so one ACP client covers them; Claude keeps its native adapter.

## Architecture

Gradle modules:

- `core`: UI (Compose/Jewel), chat state and reducer, review, plan, mermaid, voice, history UI, settings shell.
- `agent-api`: `AgentBackend`, `AgentSession`, `AgentEvent`, `AgentCapabilities`, provider interfaces.
- `agent-claude`: today's `cli/` code behind the interfaces.
- `agent-acp`: generic ACP client.
- `agent-cursor`, `agent-copilot`, `agent-antigravity`: thin ACP profiles (command, sign-in, rules, commands, MCP
  config locations).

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

The ACP client implements the client side of `fs/read_text_file`, `fs/write_text_file` and `terminal/*`, so agent
writes go through the IDE: review baselines come for free, open editors stay in sync, and Ask mode can refuse writes.

## Feature mapping

| Feature | Claude | ACP agents (Cursor, Copilot, Antigravity) |
|---|---|---|
| Chat, streaming, tool cards, stop | native | `session/update`, `session/cancel` |
| Permission prompts | `can_use_tool` control request | `session/request_permission` |
| Change review, checkpoints | CLI's original file in the tool result | intercepted `fs/write_text_file`, or `diff` tool content |
| Plan / Ask / Debug / Auto modes | as today | ACP session modes where offered, else plugin-side gate plus prompt |
| History | `~/.claude/projects` transcripts | `session/list` / `session/load` / `session/resume` where offered, else the plugin's own store |
| Rules and memory | `CLAUDE.md`, memory | `AGENTS.md`, `.cursor/rules`, `.github/copilot-instructions.md`, Antigravity rules |
| Commands | `.claude/commands` | `.cursor/commands`, Copilot prompt files, Antigravity workflows |
| MCP servers page | `claude mcp` | each agent's MCP config file |
| Sign-in | `claude auth login` | `agent login`, Copilot `/login`, `agy acp --login` |
| Edit with…, Apply, commit message, Fix | `claude -p` | each CLI's print mode, or a tool-less ACP session |

Agent-independent, stays in `core`: Mermaid, voice, notifications, Logcat/console actions, paste chips, context
ring (when usage is reported), keymap bridging.

## Phases

| Phase | Work | Done when |
|---|---|---|
| 0. Setup and spike | Repository with its own identity (done). Install the Cursor, Copilot and Antigravity CLIs; record real ACP sessions into `docs/PROTOCOL-acp.md`; confirm the feature mapping; try Android Studio's own agent window (Rabbit 2) and note what it already covers. | Protocol notes written, mapping confirmed |
| 1. Refactor | Package rename, modules, `AgentEvent`, Claude behind the interfaces | All tests pass; Claude chats behave as in Claude Chat Suite 2.53.1 |
| 2. ACP client + Cursor | ACP client, client-side fs/terminal, review via `fs/write`, Cursor profile | Chat, permissions, review and modes work with Cursor |
| 3. Copilot and Antigravity | Their profiles, sign-in, rules, commands and MCP providers | Same as phase 2 for both |
| 4. Agent UI | Agent picker per chat, per-agent settings pages, welcome screen showing installed agents | Every row of the mapping works or is hidden |
| 5. Release | Icon, screenshots, Marketplace listing, Windows checks | `verifyPlugin` reports Compatible; first upload made |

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

## Still named for Claude

Shared code is renamed: `AgentChatSettings`, `AgentChatConfigurable`, `AgentChatToolWindowFactory`,
`FixWithAgentIntention`, `AgentTask`, the `*WithAgentAction` and `*AgentChangeAction` classes, the
`agentchat-*.xml` descriptors, the `agentChat*.svg` icons and the `agentchat.dev.*` / `agentchat.plansDir`
properties. Generic UI text says "the agent".

Left as Claude on purpose, because it is the Claude adapter and moves to `agent-claude`:

- `ClaudeCli`, `ClaudeSession`, `ClaudeLogin`, `ClaudeSettingsFiles` / `ClaudeSettings`,
  `ClaudeCodeSettingsConfigurable`, and the test fake `fake_claude.py`.
- Text about Claude-only things: the Claude CLI path, sign-in, effort, compaction, `CLAUDE.md`, the Rules & Memory,
  Commands and MCP pages (still backed by Claude Code's files).

Many code comments still say "Claude" where they mean the agent; they are updated as each file moves behind
`AgentEvent`.
