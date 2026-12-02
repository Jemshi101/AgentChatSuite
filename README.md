# Agent Chat Suite

A Cursor-style chat for coding agents in Android Studio, IntelliJ IDEA and the other JetBrains IDEs. The plugin runs
the agent CLIs you already use and draws the conversation in a tool window, so your sign-in, rules, skills and MCP
servers apply as they do in the terminal. Every change an agent makes can be reviewed in the editor.

Based on [Claude Chat Suite](https://github.com/Jemshi101/ClaudeChat) 2.53.1, and maintained separately from it.
Not made by or affiliated with Anthropic, Cursor, GitHub, Google or OpenAI.

## Agents

| Agent | How the plugin talks to it | Status |
|---|---|---|
| Claude Code | `claude` stream-json (see `docs/PROTOCOL.md`) | Works |
| Cursor | `agent acp` (Agent Client Protocol, see `docs/PROTOCOL-acp.md`) | Preview |
| Antigravity | `agy acp` (ACP, Antigravity CLI 1.5.0+) | Preview |
| OpenAI Codex | `codex-acp` adapter over `codex app-server` (ACP) | Preview |
| GitHub Copilot | `copilot --acp` (ACP, public preview) | Prepared, to be tried with an account that has Copilot CLI access |

Pick the agent for each new chat in its message box, or the default in **Settings → Tools → Agent Chat Suite → New
Chats → Agent**. The plan is in [`docs/PLAN.md`](docs/PLAN.md).

## Features

For every agent, where the agent allows it (Claude Code has all of them; effort, compaction, editing an earlier
message and background tasks are Claude's):

- Chats in tabs, with history, slash commands, `@` file context, screenshots, model and effort pickers and queued
  messages.
- Modes, each in its own color: Agent, Agent · auto-edit, Plan, Ask (read-only), Debug and Auto.
- Plans as documents in an editor tab, with Mermaid flowcharts, an editable to-do list and **Build**.
- Per-change review in a changes tab and in the editor, with Accept / Reject, plus checkpoints to undo a whole turn.
- Edit in place (Cmd+Alt+K), Apply on code blocks, Fix on Alt+Enter, commit messages, right-click actions in the
  editor, project tree, console and Logcat.
- Voice input, notifications, and pages for MCP servers, commands, rules and memory.

## Side by side with Claude Chat Suite

Agent Chat Suite has its own plugin ID (`in.bleuphoenix.agentchat`), tool window (**Agent Chat**), action IDs
(`AgentChat.*`), settings file (`agentChat.xml`), notification groups, editor types, keychain entries and MCP key
variables (`AGENT_CHAT_MCP_<NAME>`), so both plugins can be installed at once. Settings and MCP keys aren't shared.

Both register the same default shortcuts (Cmd+Shift+J, Cmd+Alt+K, Cmd+Alt+J, F7, Cmd+Y / Cmd+N). With both
installed, rebind one plugin's under **Settings → Keymap**.

## Build from source

Needs a local Android Studio 2026.2, which the plugin compiles against (`androidStudioPath` in `gradle.properties`),
and a Java to start Gradle. The code compiles with JDK 21.

```bash
./gradlew buildPlugin        # → build/distributions/AgentChat-<version>.zip
./gradlew test               # unit and headless platform tests (macOS: they use /bin/sh and /usr/bin/python3)
./gradlew test --tests '*AcpLiveTest*' -Pagentchat.liveAcp=cursor,antigravity   # against the real, signed-in agents
./gradlew runIde -Pagent=cursor                                                   # new chats with Cursor (or antigravity)
./gradlew runIde             # sandboxed Android Studio with the plugin
./gradlew verifyPlugin       # Plugin Verifier against the local IDE
```

## License

GPL-3.0 (see [LICENSE](LICENSE)), with the additional attribution term in [NOTICE](NOTICE).

"Claude" is a trademark of Anthropic, PBC; "Cursor" of Anysphere, Inc.; "GitHub Copilot" of GitHub, Inc.;
"Antigravity" of Google LLC; "Codex" and "OpenAI" of OpenAI. This project isn't made by or affiliated with any of
them.
