package `in`.bleuphoenix.agentchat.agent

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.intellij.openapi.Disposable

/**
 * One chat with an agent, running in the agent's CLI. Calls may block on the CLI's pipe: make them off the EDT.
 * What the agent reports arrives as [AgentEvent]s through the [Listener].
 */
interface AgentSession : Disposable {

    interface Listener {
        /** Events translated from one message of the agent's. Called on the session's reader thread, in order. */
        fun onEvents(events: List<AgentEvent>)

        /** The agent's process exited. Called on the reader thread. */
        fun onExit(exitCode: Int, stderr: String)
    }

    /** The agent's id for this conversation, once known; history and resuming use it. */
    val sessionId: String?

    /** Sends a message; [images] are (media type, base64 data) pairs. */
    fun sendUserMessage(text: String, images: List<Pair<String, String>> = emptyList())

    /** Stops the current turn; the session stays open. */
    fun interrupt()

    /**
     * Answers [AgentEvent.PermissionRequested] or [AgentEvent.PlanProposed] [requestId]. [input] is the tool's input,
     * possibly edited (a plan's text); [updatedPermissions] are agent-specific rules to apply with an allow;
     * [denyMessage] is what the agent is told on a deny.
     */
    fun answerPermission(
        requestId: String,
        allow: Boolean,
        input: JsonObject?,
        updatedPermissions: JsonArray? = null,
        denyMessage: String = DEFAULT_DENIAL,
    )

    /** The chat's mode; each agent maps it to its own. Applies now, or when the session starts. */
    fun setMode(mode: PermissionMode)

    fun setModel(value: String)

    /** Null for the agent's default. */
    fun setEffort(level: String?)

    /** Continues the agent's session [id] (a past chat) when the session starts. */
    fun resume(id: String)

    /**
     * Opens past chat [id] now, its messages arriving as events, and continues it. Blocks until it's loaded. False
     * when the agent doesn't replay chats; the chat then shows the transcript itself (Claude) and calls [resume].
     */
    fun openPast(id: String): Boolean = false

    /**
     * Continues from a copy of the conversation that ends at message [uuid] (null: from the start), dropping what
     * came after it. Takes effect with the next message. Only meaningful when [canForkAtMessage].
     */
    fun forkAt(uuid: String?)

    /** Whether the chat can go back to an earlier message (Edit, Retry): Claude and Codex can; other ACP agents can't. */
    val canForkAtMessage: Boolean get() = true

    /**
     * Whether a message with fork point [point] can be gone back to; [first] for the chat's first message (a new
     * session). Agents that fork at cursors can't go back to a message that has none (a reopened chat's).
     */
    fun canForkAt(point: String?, first: Boolean): Boolean = canForkAtMessage

    /** Starts the agent again with the next message, continuing the same session (e.g. after signing in). */
    fun restart()

    /** Stops a background task. */
    fun stopTask(taskId: String)

    /** MCP server control, when the agent offers it in a running session. */
    val mcp: McpControl?

    companion object {
        const val DEFAULT_DENIAL = "The user denied this action."
    }
}

/** MCP servers of a running session. Callbacks may run on any thread. */
interface McpControl {
    /** Starts signing in to server [name]: [authUrl] to open in a browser, or [error]. */
    fun authenticate(name: String, onResult: (authUrl: String?, error: String?) -> Unit)

    fun reconnect(name: String, onResult: (error: String?) -> Unit)

    /** The servers and their status; not called when the agent didn't answer with a list. */
    fun status(onResult: (List<McpStatus>) -> Unit)
}
