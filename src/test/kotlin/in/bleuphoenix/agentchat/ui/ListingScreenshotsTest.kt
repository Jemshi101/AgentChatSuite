package `in`.bleuphoenix.agentchat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import `in`.bleuphoenix.agentchat.agent.AgentEvent
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.agent.ModelOption
import `in`.bleuphoenix.agentchat.agent.PermissionMode
import `in`.bleuphoenix.agentchat.agent.SlashCommand
import `in`.bleuphoenix.agentchat.agent.TaskStatus
import `in`.bleuphoenix.agentchat.cli.CliCatalog
import `in`.bleuphoenix.agentchat.cli.Effort
import `in`.bleuphoenix.agentchat.ide.CodeProblem
import `in`.bleuphoenix.agentchat.ide.FixWithAgentIntention
import `in`.bleuphoenix.agentchat.ide.FileMatch
import `in`.bleuphoenix.agentchat.plan.PlanService
import `in`.bleuphoenix.agentchat.review.FileReview
import `in`.bleuphoenix.agentchat.review.Hunk
import `in`.bleuphoenix.agentchat.review.ReviewActions
import `in`.bleuphoenix.agentchat.review.ReviewState
import `in`.bleuphoenix.agentchat.ui.compose.ChatActions
import `in`.bleuphoenix.agentchat.ui.compose.ChatScreen
import `in`.bleuphoenix.agentchat.ui.compose.PlanDocumentView
import `in`.bleuphoenix.agentchat.ui.compose.ProvideModernMarkdown
import `in`.bleuphoenix.agentchat.ui.compose.ReviewDocumentView
import org.jetbrains.jewel.intui.markdown.standalone.ProvideMarkdownStyling
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * The screenshots for the README and the JetBrains Marketplace listing, drawn offscreen with neutral sample content
 * (a made-up weather app), spread across the agents. Written to docs/screenshots only when asked, so ordinary test
 * runs leave them alone:
 *
 *     AGENTCHAT_SCREENSHOTS=1 ./gradlew test --tests '*ListingScreenshotsTest*'
 */
class ListingScreenshotsTest {

    private val enabled = System.getenv("AGENTCHAT_SCREENSHOTS") == "1"
    private val outDir = File("docs/screenshots")

    // One screenshot per agent, each showing what that agent does in the chat.

    @Test
    fun `Claude Code - a plan with its diagram`() = shoot("1-claude-code-plan", dark = true) {
        Panels(chat = { ChatScreen(planChat(), NoActions) }) {
            PlanDocumentView(PLAN, PlanService.PendingPlan(build = {}, revise = {}), onUrlClick = {})
        }
    }

    @Test
    fun `Cursor - context and the review tab, in the light theme`() = shoot("2-cursor-light", dark = false) {
        Panels(chat = { ChatScreen(commandsChat(), NoActions) }) { ReviewDocumentView(sampleReview(), NoReviewActions) }
    }

    @Test
    fun `Antigravity - debug mode and fix with the agent`() = shoot("3-antigravity-debug-and-fix", dark = true) {
        Panels(chat = { ChatScreen(debugChat(), NoActions) }) { ChatScreen(fixChat(), NoActions) }
    }

    @Test
    fun `OpenAI Codex - chat and the review tab`() = shoot("4-codex-chat-and-review", dark = true) {
        Panels(chat = { ChatScreen(reviewedChat(), NoActions) }) { ReviewDocumentView(sampleReview(), NoReviewActions) }
    }

    @Test
    fun `GitHub Copilot - tasks and an edit to allow`() = shoot("5-copilot-tasks-and-permission", dark = true) {
        Panels(chat = { ChatScreen(workingChat(), NoActions) }) { ReviewDocumentView(workingReview(), NoReviewActions) }
    }

    // ---- Sample chats ----

    private val sampleModels = listOf(
        ModelOption(CliCatalog.DEFAULT, "Default (recommended)", "Best for everyday, complex tasks", "claude-opus-5-5", Effort.LEVELS),
        ModelOption("opus", "Opus", "Most capable for complex work", "claude-opus-5-5", Effort.LEVELS),
        ModelOption("sonnet", "Sonnet", "Most efficient for simpler tasks", "claude-sonnet-5-5", Effort.LEVELS),
    )

    /** Cursor's models, as its ACP session lists them; effort is part of the model, so there's no effort picker. */
    private val cursorModels = listOf(ModelOption("default[]", "Auto", "", null))

    /** Antigravity's models, with its thinking levels as effort. */
    private val antigravityModels = listOf(
        ModelOption("gemini-4-neon", "Gemini 4 Neon", "", null, listOf("low", "medium", "high", "xhigh")),
    )

    /** Codex's models, as `codex-acp` lists them, with its reasoning effort. */
    private val codexModels = listOf("gpt-6-luna" to "6 Luna", "gpt-5.6-terra" to "5.6 Terra", "gpt-5.6-luna" to "5.6 Luna")
        .map { (id, name) -> ModelOption(id, name, "", null, listOf("low", "medium", "high", "xhigh", "max")) }

    /** Copilot's model choice, as its ACP session offers it. */
    private val copilotModels = listOf(ModelOption("auto", "Auto", "", null))

    /** The agent picker under the message box, showing [id], with that agent's models. */
    private fun ChatState.withAgent(id: String): ChatState = apply {
        agents = listOf(
            "claude" to "Claude Code", "cursor" to "Cursor", "antigravity" to "Antigravity",
            "codex" to "OpenAI Codex", "copilot" to "GitHub Copilot",
        )
        agent = id
        when (id) {
            "cursor" -> { models = cursorModels; model = "default[]"; effort = null }
            "antigravity" -> { models = antigravityModels; model = "gemini-4-neon"; effort = "high" }
            "codex" -> { models = codexModels; model = "gpt-6-luna"; effort = "medium" }
            "copilot" -> { models = copilotModels; model = "auto"; effort = null }
        }
    }

    private fun debugChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        state.mode = PermissionMode.CHOICES.first { it.id == DebugMode.ID }
        reducer.addUserMessage("After midnight the forecast still shows yesterday's date until I restart the app")
        repeat(3) { failedTool(reducer, "d$it", "Bash", """{"command":"adb logcat -d -s ${DebugMode.TAG}"}""", "adb: no devices/emulators found") }
        state.items += AssistantTextItem(
            state.newKey(),
            """
            No device is connected, so I can't read the logs yet. Likely causes:

            1. **`ForecastCache` keeps the forecast across midnight**: its 30-minute lifetime doesn't care about the date
            2. `ForecastScreen` formats "today" once, when the screen is created
            3. The device's time zone changed while the app was running

            I added `${DebugMode.TAG}` logging to `ForecastCache.get` and `ForecastScreen` to tell them apart.

            <reproduction_steps>
            1. Connect a device and open the forecast screen at 23:55
            2. Leave the app open until 00:05
            3. Pull down to refresh and check the date
            </reproduction_steps>
            """.trimIndent(),
        )
        // Antigravity reports context use, not cost.
        reducer.apply(AgentEvent.TurnEnded(failed = false, durationMs = 38_000))
        state.context = ContextUsage(used = 64_000, window = 1_048_576)
        return state.withAgent("antigravity")
    }

    private fun fixChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        val path = "src/main/kotlin/weather/ForecastRepository.kt"
        reducer.addUserMessage(
            FixWithAgentIntention.prompt(path, listOf(CodeProblem(27, "Type mismatch: inferred type is Forecast? but Forecast was expected", true))),
            listOf(FileAttachment("f1", path, lines = 27..27)),
        )
        tool(reducer, "f2", "Read", """{"file_path":"$path"}""")
        state.items += AssistantTextItem(
            state.newKey(),
            """
            `cache.get()` returns null once the cached forecast expires, but `latest()` promises a `Forecast`. Fall back
            to the network instead of forcing it with `!!`:

            ```kotlin $path
            suspend fun latest(): Forecast =
                cache.get() ?: api.forecast().also(cache::put)
            ```

            This also fills the cache after each fetch, which the caching plan needed anyway.
            """.trimIndent(),
        )
        reducer.apply(AgentEvent.TurnEnded(failed = false, durationMs = 12_000))
        state.context = ContextUsage(used = 31_000, window = 1_048_576)
        return state.withAgent("antigravity")
    }

    private fun reviewedChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        reducer.addUserMessage("Show the temperature in the user's unit and add a --units option to the CLI")
        tool(reducer, "t1", "Read", """{"file_path":"src/main/kotlin/weather/Main.kt"}""")
        tool(reducer, "t2", "Grep", """{"pattern":"Units","path":"src"}""")
        state.items += AssistantTextItem(
            state.newKey(),
            """
            Done. `main` now reads **--units** and passes it to a small `Formatter`:

            ```kotlin src/main/kotlin/weather/Main.kt
            val units = Units.parse(args.valueAfter("--units") ?: "metric")
            println(Formatter(units).temperature(reading))
            ```

            - Metric is the default, so nothing changes without the option
            - `Formatter` rounds to one decimal place
            """.trimIndent(),
        )
        tool(reducer, "t3", "Edit", """{"file_path":"src/main/kotlin/weather/Main.kt","old_string":"a","new_string":"b"}""")
        tool(reducer, "t4", "Bash", """{"command":"./gradlew test"}""")
        reducer.apply(AgentEvent.TurnEnded(failed = false, durationMs = 41_000))
        val review = sampleReview()
        reducer.addChanges(review.files.map { it.path }, review)
        state.review = review
        state.editedFiles += review.files.map { it.path }
        state.context = ContextUsage(used = 48_000, window = 272_000)
        return state.withAgent("codex")
    }

    private fun planChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        reducer.addUserMessage("Plan offline caching for the forecast screen")
        tool(reducer, "t1", "Agent", """{"description":"Find how forecasts are loaded","prompt":"…"}""")
        state.items += AssistantTextItem(
            state.newKey(),
            "The forecast is fetched on every launch. The plan keeps the last forecast for 30 minutes and shows it " +
                "straight away while a fresh one loads.",
        )
        reducer.handle(json("""{"type":"result","subtype":"success","duration_ms":64000,"total_cost_usd":0.34}"""))
        state.mode = PermissionMode.CHOICES.first { it.id == "plan" }
        state.models = sampleModels
        return state.withAgent("claude")
    }

    private fun workingChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        reducer.addUserMessage("Build the caching plan")
        state.items += AssistantTextItem(state.newKey(), "Starting with the cache, then the repository.")
        tool(reducer, "t1", "Write", """{"file_path":"src/main/kotlin/weather/ForecastCache.kt","content":"…"}""")
        tool(reducer, "t2", "Bash", """{"command":"./gradlew test --tests '*ForecastCacheTest*'"}""")
        // Copilot asks before each edit, with the change to review.
        val repository = "src/main/kotlin/weather/ForecastRepository.kt"
        reducer.handle(json("""{"type":"assistant","message":{"id":"m9","content":[{"type":"tool_use","id":"t9","name":"Edit","input":{"file_path":"$repository"}}]}}"""))
        reducer.apply(
            AgentEvent.PermissionRequested(
                requestId = "r1",
                toolName = "Edit",
                displayName = "Edit",
                detail = repository,
                reason = null,
                input = json("""{"file_path":"$repository","old_string":"api.forecast()","new_string":"cache.get() ?: api.forecast().also(cache::put)"}"""),
                alwaysOptions = listOf(AlwaysAllowOption("Always allow", "Remembered by the agent", JsonObject())),
                reviewable = true,
            ),
        )
        listOf(
            Triple("Add ForecastCache with a 30-minute lifetime", null, TaskStatus.Completed),
            Triple("Run the cache tests", null, TaskStatus.Completed),
            Triple("Read from the cache in ForecastRepository", "Reading from the cache", TaskStatus.InProgress),
            Triple("Show the cached forecast while refreshing", null, TaskStatus.Pending),
        ).forEachIndexed { i, (subject, active, status) -> state.tasks += TaskEntry("$i", subject, active).apply { this.status = status } }
        val review = workingReview()
        state.review = review
        state.editedFiles += review.files.map { it.path }
        state.activityExpanded = true
        state.busy = true
        state.status = "Waiting for permission…"
        state.context = ContextUsage(used = 86_000, window = 264_000)
        return state.withAgent("copilot")
    }

    /** What Copilot has changed so far in [workingChat]: the new cache. */
    private fun workingReview() = ReviewState().apply {
        files += FileReview("/work/weather/src/main/kotlin/weather/ForecastCache.kt", "", created = true).apply { update(CACHE) }
    }

    private fun commandsChat(): ChatState {
        val state = ChatState()
        val reducer = ChatEventReducer(state)
        reducer.addUserMessage(
            "Why does the forecast flicker on rotation?",
            listOf(FileAttachment("a1", "src/main/kotlin/weather/ForecastScreen.kt", lines = 40..72)),
        )
        state.items += AssistantTextItem(state.newKey(), "The screen reloads on every configuration change. Keeping the state in the view model fixes it.")
        reducer.endTurn()
        // Cursor's commands are the project's .cursor/commands files; it reports no context use.
        val commands = listOf(
            SlashCommand("review-changes", "Review the uncommitted changes", ""),
            SlashCommand("write-tests", "Write unit tests for the open file", ""),
            SlashCommand("release-notes", "Draft release notes from recent commits", ""),
        )
        state.commands = commands
        state.withAgent("cursor")
        state.activeFile = ActiveFile("src/main/kotlin/weather/ForecastScreen.kt", null)
        state.attachments += FileAttachment("a2", "src/main/kotlin/weather/ForecastViewModel.kt")
        state.input.edit { append("Also check @Fore") }
        state.mention = MentionState(
            "Fore", 11,
            listOf(
                FileMatch("src/main/kotlin/weather/ForecastRepository.kt", false),
                FileMatch("src/main/kotlin/weather/ForecastViewModel.kt", false),
                FileMatch("src/test/kotlin/weather", true),
            ),
            selected = 0,
        )
        return state
    }

    private fun sampleReview(): ReviewState {
        val review = ReviewState()
        review.files += FileReview("/work/weather/src/main/kotlin/weather/Main.kt", MAIN_BEFORE, created = false).apply { update(MAIN_AFTER) }
        review.files += FileReview("/work/weather/src/main/kotlin/weather/Formatter.kt", "", created = true).apply { update(FORMATTER) }
        return review
    }

    private fun tool(reducer: ChatEventReducer, id: String, name: String, input: String) {
        reducer.handle(json("""{"type":"assistant","message":{"id":"m$id","content":[{"type":"tool_use","id":"$id","name":"$name","input":$input}]}}"""))
        reducer.handle(json("""{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"$id","content":"ok"}]}}"""))
    }

    private fun failedTool(reducer: ChatEventReducer, id: String, name: String, input: String, error: String) {
        reducer.handle(json("""{"type":"assistant","message":{"id":"m$id","content":[{"type":"tool_use","id":"$id","name":"$name","input":$input}]}}"""))
        reducer.handle(json("""{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"$id","content":"$error","is_error":true}]}}"""))
    }

    private fun json(text: String) = JsonParser.parseString(text).asJsonObject

    // ---- Drawing ----

    /** The chat panel on the left, as docked in the IDE, and an editor tab or a second chat on the right. */
    @Composable
    private fun Panels(chat: @Composable () -> Unit, right: @Composable () -> Unit) {
        Row {
            Box(Modifier.width(CHAT_WIDTH.dp).fillMaxHeight()) { chat() }
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0x40808080)))
            Box(Modifier.width((WIDTH - CHAT_WIDTH - 1).dp).fillMaxHeight()) { right() }
        }
    }

    private fun shoot(name: String, dark: Boolean, content: @Composable () -> Unit) {
        if (!enabled) return
        outDir.mkdirs()
        val density = 1.5f
        val scene = ImageComposeScene((WIDTH * density).toInt(), (HEIGHT * density).toInt(), Density(density)) {
            IntUiTheme(isDark = dark) { ProvideMarkdownStyling { ProvideModernMarkdown { content() } } }
        }
        try {
            // Markdown is parsed off the UI thread; render frames until it has landed.
            var time = 0L
            repeat(40) {
                scene.render(time)
                time += 50_000_000L
                Thread.sleep(30)
            }
            File(outDir, "$name.png").writeBytes(scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 800
        const val CHAT_WIDTH = 480

        /** Actions that do nothing: these chats are only drawn. */
        val NoActions: ChatActions = Proxy.newProxyInstance(ChatActions::class.java.classLoader, arrayOf(ChatActions::class.java)) { _, method, _ ->
            if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        } as ChatActions

        val NoReviewActions = object : ReviewActions {
            override fun acceptHunk(file: FileReview, hunk: Hunk) = Unit
            override fun rejectHunk(file: FileReview, hunk: Hunk) = Unit
            override fun acceptFiles(files: List<FileReview>) = Unit
            override fun rejectFiles(files: List<FileReview>) = Unit
            override fun openAt(file: FileReview, line: Int) = Unit
        }

        val MAIN_BEFORE = """
            |package weather
            |
            |fun main(args: Array<String>) {
            |    val reading = WeatherClient().current()
            |    println("${'$'}{reading.celsius} °C")
            |}
            |""".trimMargin()

        val MAIN_AFTER = """
            |package weather
            |
            |fun main(args: Array<String>) {
            |    val units = Units.parse(args.valueAfter("--units") ?: "metric")
            |    val reading = WeatherClient().current()
            |    println(Formatter(units).temperature(reading))
            |}
            |""".trimMargin()

        val FORMATTER = """
            |package weather
            |
            |class Formatter(private val units: Units) {
            |    fun temperature(reading: Reading): String = when (units) {
            |        Units.METRIC -> "%.1f °C".format(reading.celsius)
            |        Units.IMPERIAL -> "%.1f °F".format(reading.celsius * 9 / 5 + 32)
            |    }
            |}
            |""".trimMargin()

        val CACHE = """
            |package weather
            |
            |class ForecastCache(private val clock: Clock, private val lifetime: Duration = 30.minutes) {
            |    private var saved: Pair<Instant, Forecast>? = null
            |
            |    fun get(): Forecast? = saved?.takeIf { clock.now() - it.first < lifetime }?.second
            |
            |    fun put(forecast: Forecast) {
            |        saved = clock.now() to forecast
            |    }
            |}
            |""".trimMargin()

        val PLAN = """
            |# Offline caching for the forecast screen
            |
            |## Overview
            |Keep the last forecast for 30 minutes and show it straight away while a fresh one loads, so the screen
            |isn't empty on a slow network.
            |
            |```mermaid
            |flowchart TD
            |    A[Forecast screen opens] --> B{Cached forecast under 30 min?}
            |    B -->|yes| C[Show cached forecast]
            |    B -->|no| D[Show loading state]
            |    C --> E[Fetch in the background]
            |    D --> E
            |    E --> F([Show fresh forecast])
            |    E -.->|offline| C
            |```
            |
            |## Changes
            |1. `ForecastCache.kt`: a new in-memory cache with a 30-minute lifetime.
            |2. `ForecastRepository.kt`: read from the cache first, then refresh it after each fetch.
            |3. `ForecastScreen.kt`: show the cached forecast with an "Updating…" label while refreshing.
            |
            |## To-dos
            |- [ ] Add ForecastCache with a 30-minute lifetime
            |- [ ] Read from the cache in ForecastRepository
            |- [ ] Show the cached forecast while refreshing
            |- [ ] Unit tests for expiry and the offline path
            |""".trimMargin()
    }
}
