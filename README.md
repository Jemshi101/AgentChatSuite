# Agent Chat Suite

**One chat for your coding agents, inside your IDE.** Work with Claude Code, Cursor, Antigravity, OpenAI Codex and
GitHub Copilot in Android Studio, IntelliJ IDEA and every JetBrains IDE, in a Cursor-style chat where every change an
agent makes can be reviewed before it stays.

[![JetBrains Marketplace](https://img.shields.io/badge/JetBrains_Marketplace-Agent_Chat_Suite-6E56CF)](https://plugins.jetbrains.com/plugin/36687-agent-chat-suite)
[![Release](https://img.shields.io/github/v/release/Jemshi101/AgentChatSuite?color=6E56CF)](https://github.com/Jemshi101/AgentChatSuite/releases)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-6E56CF)](LICENSE)

![The five agents in one chat](docs/screenshots/0-five-agents.png)

No new account and no new subscription: the plugin runs the agent CLIs you already use, so your sign-in, rules,
skills and MCP servers apply as they do in the terminal.

- **Review every change**: accept or reject each hunk in a changes tab or right in the editor, or undo a whole turn.
- **Plans you can trust**: read and edit the agent's plan, with flowcharts and a to-do list, then press **Build**.
- **You stay in control**: Agent, auto-edit, Plan, Ask, Debug and Auto modes, and a diff before you allow an edit.
- **Made for Android Studio too**: send Logcat output to fix, Fix on Alt+Enter, edit in place, commit messages.

Based on [Claude Chat Suite](https://github.com/Jemshi101/ClaudeChat) 2.53.1, and maintained separately from it.
Not made by or affiliated with Anthropic, Cursor, GitHub, Google or OpenAI.

## Agents

| Agent | How the plugin talks to it | Status |
|---|---|---|
| Claude Code | `claude` stream-json (see `docs/PROTOCOL.md`) | Works |
| Cursor | `agent acp` (Agent Client Protocol, see `docs/PROTOCOL-acp.md`) | Preview |
| Antigravity | `agy acp` (ACP, Antigravity CLI 1.5.0+) | Preview |
| OpenAI Codex | `codex-acp` adapter over `codex app-server` (ACP) | Preview |
| GitHub Copilot | `copilot --acp` (ACP, public preview) | Preview |

Pick the agent for each new chat in its message box, or the default in **Settings → Tools → Agent Chat Suite → New
Chats → Agent**. The plan is in [`docs/PLAN.md`](docs/PLAN.md).

## Install

1. From [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/36687-agent-chat-suite): **Settings → Plugins →
   Marketplace**, search for Agent Chat Suite, install.
2. Or get `AgentChat-<version>.zip` from [GitHub Releases](https://github.com/Jemshi101/AgentChatSuite/releases) (or
   build it, below), then **Settings → Plugins → ⚙ → Install Plugin from Disk…**, pick the zip, restart.
3. Install at least one agent CLI (Claude Code, Cursor, Antigravity, Codex with `codex-acp`, or GitHub Copilot) and
   open the **Agent Chat** tool window on the right.

## Screenshots

| | |
|---|---|
| ![Claude Code: plans you can read, edit and build](docs/screenshots/1-claude-code-plan.png) | ![Cursor: give it the right context](docs/screenshots/2-cursor-light.png) |
| **Claude Code**: plans you can read, edit and build | **Cursor**: the right context, and its changes to review (light theme) |
| ![Antigravity: debug and fix without leaving the IDE](docs/screenshots/3-antigravity-debug-and-fix.png) | ![OpenAI Codex: review every change before it stays](docs/screenshots/4-codex-chat-and-review.png) |
| **Antigravity**: debug and fix without leaving the IDE | **OpenAI Codex**: review every change before it stays |
| ![GitHub Copilot: you stay in control](docs/screenshots/5-copilot-tasks-and-permission.png) | |
| **GitHub Copilot**: asks before each edit, with the change to review | |

## Features

For every agent, where the agent allows it (Claude Code has all of them; editing an earlier message works with Claude
and Codex; effort with Claude, Antigravity and Codex; compaction and background tasks are Claude's):

- Chats in tabs, with history, slash commands, `@` file context, screenshots, model and effort pickers and queued
  messages.
- Modes, each in its own color: Agent, Agent · auto-edit, Plan, Ask (read-only), Debug and Auto.
- Plans as documents in an editor tab, with Mermaid flowcharts, an editable to-do list and **Build**.
- Per-change review in a changes tab and in the editor, with Accept / Reject, plus checkpoints to undo a whole turn.
- Edit in place (Cmd+Alt+K), Apply on code blocks, Fix on Alt+Enter, commit messages, right-click actions in the
  editor, project tree, console and Logcat.
- Voice input, notifications, and pages for MCP servers, commands, rules and memory.
- Custom commands for all projects shared between machines: **Export to Folder…** and **Import from Folder…** on the
  Commands page copy every agent's commands (Claude Code, Cursor, Codex, Antigravity) to and from a folder, a
  network share say, after showing what's new and changed. Nothing is deleted on either side.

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
./gradlew test --tests '*AcpLiveTest*' -Pagentchat.liveAcp=cursor,antigravity,codex,copilot   # the real, signed-in agents
./gradlew runIde -Pagent=cursor      # new chats with Cursor (or antigravity, codex, copilot)
./gradlew runIde             # sandboxed Android Studio with the plugin
./gradlew verifyPlugin       # Plugin Verifier against the local IDE
```

## Publishing

### Making a release

1. Bump `version` in `build.gradle.kts` (the IDE only updates to a higher version) and add a line to `changeNotes`.
2. `./gradlew clean test buildPlugin verifyPlugin`: all tests pass and the verifier reports **Compatible**.
3. Commit as `<version>: <what changed>` and push.
4. Tag it `v<version>` and attach `build/distributions/AgentChat-<version>.zip` to a GitHub release.
5. Publish to JetBrains Marketplace (below).

### JetBrains Marketplace

The listing shows the latest 8 entries of `changeNotes`, with a link to GitHub Releases for the rest.

**First version:** JetBrains requires the first upload to be made by hand: at
[plugins.jetbrains.com](https://plugins.jetbrains.com) → your profile → **Upload plugin**, pick the zip, license
**GPL-3.0**, source code `https://github.com/Jemshi101/AgentChatSuite`. JetBrains reviews it before it's listed.

**Later versions** publish from Gradle. The secrets come from environment variables, never the repo:

```bash
export PUBLISH_TOKEN=…                        # plugins.jetbrains.com → profile → My Tokens
# Optional, signs the plugin (Marketplace also signs it):
export CERTIFICATE_CHAIN_FILE=~/.bleuphoenix-signing/chain.crt
export PRIVATE_KEY_FILE=~/.bleuphoenix-signing/private.pem
export PRIVATE_KEY_PASSWORD=…
./gradlew publishPlugin
```

To make a signing certificate once, outside the repo (the same one Claude Chat Suite uses, if it's already there):

```bash
mkdir -p ~/.bleuphoenix-signing && cd ~/.bleuphoenix-signing
openssl genpkey -aes-256-cbc -algorithm RSA -out private.pem -pkeyopt rsa_keygen_bits:4096
openssl req -key private.pem -new -x509 -days 3650 -out chain.crt -subj "/CN=BleuPhoenix"
```

## License

GPL-3.0 (see [LICENSE](LICENSE)), with the additional attribution term in [NOTICE](NOTICE).

"Claude" is a trademark of Anthropic, PBC; "Cursor" of Anysphere, Inc.; "GitHub Copilot" of GitHub, Inc.;
"Antigravity" of Google LLC; "Codex" and "OpenAI" of OpenAI. This project isn't made by or affiliated with any of
them.
