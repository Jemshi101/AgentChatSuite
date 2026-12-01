package `in`.bleuphoenix.agentchat.agent

import com.google.gson.JsonObject
import `in`.bleuphoenix.agentchat.cli.ModelOption
import `in`.bleuphoenix.agentchat.cli.SlashCommand
import `in`.bleuphoenix.agentchat.ui.AlwaysAllowOption
import `in`.bleuphoenix.agentchat.ui.McpStatus
import `in`.bleuphoenix.agentchat.ui.TaskStatus

/**
 * What an agent reports during a chat, independent of its wire protocol. Each agent's translator (Claude's
 * stream-json in `ClaudeEventTranslator`; ACP later) turns its own messages into these, and `ChatEventReducer`
 * applies them to the chat state.
 *
 * The UI types some events carry ([McpStatus], [AlwaysAllowOption], [TaskStatus], [SlashCommand]) move into the
 * agent API module when the code is split into modules.
 */
sealed interface AgentEvent {

    // --- session -------------------------------------------------------------------------------------------------

    /** The agent (re)started its session; a background task that finished while idle may start a turn now. */
    data object SessionStarted : AgentEvent

    /** The conversation was cleared (`/clear`): the view starts over. */
    data object ConversationReset : AgentEvent

    /** The last conversation message the agent reported: where a new message would fork from. */
    data class ForkPoint(val id: String) : AgentEvent

    /** The agent's permission mode, in the agent's own terms (Claude: `--permission-mode` values). */
    data class ModeReported(val mode: String) : AgentEvent

    /** The model replies run on. */
    data class ModelReported(val model: String) : AgentEvent

    /** The models the agent offers, with the current one and its effort level when the agent reports them. */
    data class ModelsReported(val models: List<ModelOption>, val current: String?, val effort: String?) : AgentEvent

    data class McpServersReported(val servers: List<McpStatus>) : AgentEvent

    data class CommandsChanged(val commands: List<SlashCommand>) : AgentEvent

    /** What the agent is doing, for the status line while a turn runs ("Thinking…", "Compacting…"). */
    data class Status(val label: String) : AgentEvent

    data class Notice(val text: String, val isError: Boolean) : AgentEvent

    // --- context -------------------------------------------------------------------------------------------------

    /** Tokens in the context now. */
    data class ContextUsed(val tokens: Long) : AgentEvent

    /** The conversation was summarised to free context; [before] and [after] in tokens when known. */
    data class Compacted(val automatic: Boolean, val before: Long?, val after: Long?) : AgentEvent

    // --- replies -------------------------------------------------------------------------------------------------

    /** A message the user sent earlier, from a replayed past chat. */
    data class UserMessage(val text: String) : AgentEvent

    /** A streamed text block begins; [TextDelta]s with the same [id] follow. */
    data class TextStarted(val id: String) : AgentEvent

    data class TextDelta(val id: String, val text: String) : AgentEvent

    /** A whole text block that wasn't streamed. */
    data class Text(val text: String) : AgentEvent

    /**
     * A reply the agent made up for a failed request. [text] is what it said (may be empty), [code] its error code;
     * [authRequired] when the agent isn't signed in.
     */
    data class ReplyFailed(val text: String, val code: String, val authRequired: Boolean) : AgentEvent

    // --- tools ---------------------------------------------------------------------------------------------------

    /**
     * A tool call to show as a card. [id] matches its [ToolFinished]; [diffable] when its card can show the change
     * after the fact. [isAgent] marks a sub-agent call (of [agentType] when known); [isShell] a shell command.
     */
    data class ToolStarted(
        val id: String?,
        val name: String,
        val summary: String,
        val input: JsonObject?,
        val filePath: String?,
        val diffable: Boolean,
        val isAgent: Boolean = false,
        val agentType: String? = null,
        val isShell: Boolean = false,
    ) : AgentEvent

    /**
     * A tool call ended. [raw] is the agent's own result details (Claude: `tool_use_result`, which for edits holds
     * the file before the change as `originalFile`). [backgroundTaskId] and [outputFile] are set for a command moved
     * to the background. [filePath] names the file when the call's start didn't.
     */
    data class ToolFinished(
        val id: String?,
        val text: String,
        val isError: Boolean,
        val raw: JsonObject? = null,
        val backgroundTaskId: String? = null,
        val outputFile: String? = null,
        val filePath: String? = null,
    ) : AgentEvent

    /** Progress of a sub-agent started by tool call [toolId]. Null fields are unchanged. */
    data class SubagentProgress(
        val toolId: String,
        val agentType: String?,
        val activity: String?,
        val toolUses: Int?,
        val tokens: Long?,
        val done: Boolean,
    ) : AgentEvent

    // --- to-dos --------------------------------------------------------------------------------------------------

    data class TodoAdded(val id: String, val subject: String, val activeForm: String?) : AgentEvent

    /** Null fields are unchanged. */
    data class TodoUpdated(val id: String, val subject: String?, val activeForm: String?, val status: TaskStatus?) : AgentEvent

    data class TodoRemoved(val id: String) : AgentEvent

    // --- background work ----------------------------------------------------------------------------------------

    data class BackgroundStarted(val id: String, val type: String, val description: String) : AgentEvent

    data class BackgroundActivity(val id: String, val description: String?) : AgentEvent

    /**
     * A background task ended with the agent's [status] ("completed", "failed", "killed", …). [announce] when the
     * chat should say so; [outputFile] holds its output.
     */
    data class BackgroundFinished(val id: String, val status: String, val announce: Boolean, val outputFile: String? = null) : AgentEvent

    /** The full list of running background tasks: adds any missed and finishes the ones gone. */
    data class BackgroundRunning(val tasks: List<BackgroundStarted>) : AgentEvent

    // --- questions for the user ----------------------------------------------------------------------------------

    /**
     * The agent asks to run a tool. [requestId] goes back with the answer; [reason] says why it asked;
     * [reviewable] when the change can be reviewed before allowing it.
     */
    data class PermissionRequested(
        val requestId: String,
        val toolName: String,
        val displayName: String,
        val detail: String,
        val reason: String?,
        val input: JsonObject?,
        val alwaysOptions: List<AlwaysAllowOption>,
        val reviewable: Boolean,
    ) : AgentEvent

    /** A plan waiting for the user's decision. */
    data class PlanProposed(val requestId: String, val plan: String, val planFilePath: String?, val input: JsonObject) : AgentEvent

    // --- turns ---------------------------------------------------------------------------------------------------

    /** The agent works without a new user message (e.g. building a plan approved after its turn ended). */
    data class TurnStarted(val status: String) : AgentEvent

    /**
     * The turn is over. [turnLimit] when it paused at the step limit ([turns] taken); [failed] otherwise when it
     * didn't succeed, with the agent's [message] or [subtype]. [contextWindow] is the model's window when reported.
     */
    data class TurnEnded(
        val failed: Boolean,
        val turnLimit: Boolean = false,
        val turns: String? = null,
        val message: String? = null,
        val subtype: String? = null,
        val durationMs: Long? = null,
        val apiDurationMs: Long? = null,
        val costUsd: Double? = null,
        val contextWindow: Long? = null,
    ) : AgentEvent
}
