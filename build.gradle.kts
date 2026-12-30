import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

group = "in.bleuphoenix.agentchat"
version = "0.1.14"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

/** Jewel markdown modules bundled with the IDE; also declared in plugin.xml. */
val JEWEL_MARKDOWN_MODULES = listOf(
    "intellij.platform.jewel.markdown.core",
    "intellij.platform.jewel.markdown.ideLafBridgeStyling",
    "intellij.platform.jewel.markdown.extensions.gfmStrikethrough",
    "intellij.platform.jewel.markdown.extensions.autolink",
)

dependencies {
    intellijPlatform {
        local(providers.gradleProperty("androidStudioPath"))
        composeUI()
        JEWEL_MARKDOWN_MODULES.forEach { bundledModule(it) }
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
    // Jewel's standalone theme, used by offscreen render tests (the IDE bridge theme needs a running IDE).
    // The IDE's lib folder: Contents/lib in the macOS app, lib in a Windows or Linux install.
    testImplementation(files(providers.gradleProperty("androidStudioPath").map { studio ->
        listOf("Contents/lib", "lib").map { file("$studio/$it/testFramework.jar") }.firstOrNull { it.exists() }
            ?: file("$studio/Contents/lib/testFramework.jar")
    }))
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    buildSearchableOptions = false
    pluginVerification {
        ides {
            local(file(providers.gradleProperty("androidStudioPath").get()))
            // Not Android-specific: also checked against IntelliJ IDEA, so it's listed for all JetBrains IDEs.
            listOf("2026.2.4", "2026.3").forEach { create(IntelliJPlatformType.IntellijIdea, it) }
        }
    }
    pluginConfiguration {
        ideaVersion {
            // 2026.2.3: older 2026.2 builds lack Jewel functions the chat calls (VerticallyScrollableContainer, Markdown).
            sinceBuild = "262.10968"
            // No upper bound, so Android Studio updates don't disable the plugin. Recheck after major updates.
            untilBuild = provider { null }
        }
        changeNotes = recentNotes("""
            <ul>
              <li>0.1.14: Settings → Commands has Export to Folder… and Import from Folder… to share every agent's
                  commands for all projects between machines through a folder (a network share): a preview shows
                  what's new and changed first, and nothing is deleted. Chat tabs scroll with the mouse wheel, show
                  ‹ › when some are hidden, keep the selected one in view, and can be dragged or moved from their menu.</li>
              <li>0.1.13: /btw &lt;question&gt; asks a quick side question with any agent, even while it works. It's
                  answered apart from the chat, from the conversation so far, above the message box; the agent keeps
                  working and never sees it.</li>
              <li>0.1.12: On Windows, edit cards and the changed files list show paths relative to the project, and
                  the file's name, instead of the whole C:\Users\… path.</li>
              <li>0.1.11: Command cards show a short description (the agent's own, or the programs the command runs:
                  git branch · grep · git push) instead of the raw command. Hovering shows the command; expanding shows
                  it in full with its output.</li>
              <li>0.1.10: Tests and analysis run without asking also with their output trimmed or filtered
                  (./gradlew test 2>&amp;1 | tail -50), chained (flutter analyze &amp;&amp; flutter test) or in PowerShell.
                  Reading logs doesn't ask either: *.log files, log folders (~/Library/Logs, Android Studio's log)
                  and adb logcat -d.</li>
              <li>0.1.9: Deleting a file that was there before (committed, or before the agent changed it) is a change
                  to review: Reject puts the file back, Accept leaves it deleted. Committed files the agent deletes
                  without editing (rm, git rm) are listed too, with their text from git.</li>
              <li>0.1.8: A changed file that's deleted afterwards (by the agent or anyone) stays in the changed files
                  with a "deleted" chip and only Dismiss: there's nothing left to review, accept or reject.</li>
              <li>0.1.7: On Windows, agents' PowerShell commands that move into the project and run read-only programs
                  (Set-Location …; git status; flutter --version) no longer ask. flutter, dart and git --version count
                  as read-only everywhere.</li>
              <li>0.1.6: Antigravity and Cursor install on Windows too. Every agent's install command can be selected
                  and copied, in the chat and in Settings. PowerShell scripts that only read the project, as agents run
                  them on Windows, no longer ask. The chat's scrollbar moves the same way as the conversation.</li>
              <li>0.1.5: New chats use the first installed agent until you choose one. An agent that isn't installed
                  can be picked, and the chat offers to install it (Install, Check again). Settings has an Agents
                  section with each agent's path, Check and Install, and Claude Code's own options in their own section.
                  Agents that don't offer "Always allow" (Antigravity) get the plugin's own. Tests and code analysis
                  (Gradle test and lint tasks, flutter test, npm test, pytest…) run without asking; turn it off in
                  Settings. Tool cards show paths relative to the project.</li>
              <li>0.1.4: Chats are named after what they're about, not their first message: the agent's own name for
                  the chat, or for Claude Code and GitHub Copilot a short name asked of the agent after its first reply.
                  The name shows in the history too, and a name you give wins. Turn it off in Settings: Name chats after
                  what they're about.</li>
              <li>0.1.3: A clearer description of what the plugin does for each agent, and how to get started with
                  each one.</li>
              <li>0.1.2: Rename chats with every agent. Cursor, Antigravity, Codex and Copilot chats keep their new name
                  in the history and recent chats too, and the history page offers Rename for them (Delete stays
                  Claude Code's).</li>
              <li>0.1.1: Rename a chat from its tab: right-click (or Ctrl+click on macOS) a tab for Rename…, Close and
                  Close Other Chats. A Claude Code chat's new name is saved to its history too, as /rename does.</li>
              <li>0.1.0: First version of Agent Chat Suite, based on Claude Chat Suite 2.53.1, with Cursor,
                  Antigravity, OpenAI Codex and GitHub Copilot in preview beside Claude Code, through the Agent Client Protocol: chat, permission
                  prompts, review of every edit, modes, plans, each agent's own models, history, sign-in, Edit with…,
                  Apply and commit messages. Pick the agent per chat in the message box; the MCP, Commands and Rules
                  pages show each agent's own files. Its own plugin ID, tool window, actions, settings and MCP keys,
                  so it installs beside Claude Chat Suite.</li>
            </ul>
        """.trimIndent())
    }
    // Signing and publishing read their secrets from the environment, never from the repo:
    //   CERTIFICATE_CHAIN_FILE, PRIVATE_KEY_FILE, PRIVATE_KEY_PASSWORD  (see README: Publishing)
    //   PUBLISH_TOKEN                                                   (a JetBrains Marketplace token)
    signing {
        certificateChainFile = providers.environmentVariable("CERTIFICATE_CHAIN_FILE").map { file(it) }
        privateKeyFile = providers.environmentVariable("PRIVATE_KEY_FILE").map { file(it) }
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
    }
}

/** The listing shows the latest [count] versions' notes. */
fun recentNotes(all: String, count: Int = 8): String {
    val items = Regex("<li>.*?</li>", RegexOption.DOT_MATCHES_ALL).findAll(all).map { it.value }.toList()
    return "<ul>\n" + items.take(count).joinToString("\n") + "\n</ul>\n" +
        "<p>All versions: <a href=\"https://github.com/Jemshi101/AgentChatSuite/releases\">GitHub Releases</a>.</p>\n"
}

// Sandbox runs for manual and scripted checks:
//   -PrunIdeProject=<dir>   open that project without the trust prompt
//   -PautoPrompt=<text>     the first chat sends this in Plan mode (see ChatPanel.sendDevAutoPrompt)
//   -PautoMode=<id>         ...or in this permission mode instead (e.g. acceptEdits)
//   -PautoAttach=<paths>    ...with these files or images attached (path-separator separated)
//   -PautoResume            ...as a follow-up in the project's most recent chat
//   -PautoSteps=<a||b>      ...then, after each turn, the next step ("edit:<text>" edits the last message,
//                           "model:<value>" picks a model)
//   -PtestScript=<file>     run a Performance Testing plugin script (%sleep, %takeScreenshot, %exitApp, ...)
tasks.named<RunIdeTask>("runIde") {
    providers.gradleProperty("runIdeProject").orNull?.let { project ->
        args(project)
        jvmArgs("-Didea.trust.all.projects=true")
    }
    providers.gradleProperty("autoPrompt").orNull?.let { jvmArgs("-Dagentchat.dev.autoPrompt=$it") }
    providers.gradleProperty("autoMode").orNull?.let { jvmArgs("-Dagentchat.dev.autoMode=$it") }
    providers.gradleProperty("autoAttach").orNull?.let { jvmArgs("-Dagentchat.dev.autoAttach=$it") }
    providers.gradleProperty("autoResume").orNull?.let { jvmArgs("-Dagentchat.dev.autoResume=true") }
    providers.gradleProperty("autoSteps").orNull?.let { jvmArgs("-Dagentchat.dev.autoSteps=$it") }
    // Until chats have an agent picker: -Pagent=cursor or -Pagent=antigravity runs new chats with that agent.
    providers.gradleProperty("agent").orNull?.let { jvmArgs("-Dagentchat.dev.agent=$it") }
    providers.gradleProperty("testScript").orNull?.let {
        // Compose panels draw through Skia by default, which %takeScreenshot can't capture.
        jvmArgs("-Dtestscript.filename=$it", "-Dcompose.swing.render.on.graphics=true")
    }
}

// Tests write plan files under build/, not the user's ~/.claude/plans (see PlanFiles).
tasks.named<Test>("test") {
    systemProperty("agentchat.plansDir", layout.buildDirectory.dir("test-plans").get().asFile.path)
    // AcpLiveTest talks to the installed agents only when asked: -Pagentchat.liveAcp=cursor,antigravity
    providers.gradleProperty("agentchat.liveAcp").orNull?.let {
        systemProperty("agentchat.liveAcp", it)
        outputs.upToDateWhen { false }
    }
}
