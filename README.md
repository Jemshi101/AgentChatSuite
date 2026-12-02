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
| GitHub Copilot | `copilot --acp` (ACP, public preview) | Preview |

Pick the agent for each new chat in its message box, or the default in **Settings → Tools → Agent Chat Suite → New
Chats → Agent**. The plan is in [`docs/PLAN.md`](docs/PLAN.md).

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

Signing and the Marketplace token come from the environment, never from the repository:

| Variable | What |
|---|---|
| `CERTIFICATE_CHAIN_FILE` | Path to the certificate chain (`chain.crt`) |
| `PRIVATE_KEY_FILE` | Path to the private key (`private.pem`) |
| `PRIVATE_KEY_PASSWORD` | The key's password |
| `PUBLISH_TOKEN` | A JetBrains Marketplace token (Marketplace → profile → My Tokens) |

A signing key and certificate can be made once, as in JetBrains'
[Plugin Signing](https://plugins.jetbrains.com/docs/intellij/plugin-signing.html) guide:

```bash
openssl genpkey -aes-256-cbc -algorithm RSA -out private_encrypted.pem -pkeyopt rsa_keygen_bits:4096
openssl rsa -in private_encrypted.pem -out private.pem
openssl req -key private.pem -new -x509 -days 3650 -out chain.crt
```

Then:

```bash
./gradlew clean test buildPlugin verifyPlugin   # everything green, verifier says Compatible
./gradlew signPlugin                            # → build/distributions/AgentChat-<version>-signed.zip
./gradlew publishPlugin                         # later versions; the first is uploaded by hand
```

The Marketplace takes a new plugin's first version only through its website (**Upload plugin**, with the signed zip),
and reviews it before it's listed. Later versions go up with `publishPlugin`.

## License

GPL-3.0 (see [LICENSE](LICENSE)), with the additional attribution term in [NOTICE](NOTICE).

"Claude" is a trademark of Anthropic, PBC; "Cursor" of Anysphere, Inc.; "GitHub Copilot" of GitHub, Inc.;
"Antigravity" of Google LLC; "Codex" and "OpenAI" of OpenAI. This project isn't made by or affiliated with any of
them.
