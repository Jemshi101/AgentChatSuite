package `in`.bleuphoenix.agentchat.ui

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import `in`.bleuphoenix.agentchat.agent.SessionInfo

/**
 * Names the user gave chats whose history the agent keeps (Cursor, Antigravity, Codex, Copilot): their `session/list`
 * has no way to rename one, so the plugin remembers the name, by agent and session, in the project's workspace file.
 * Claude's names go in its transcript instead (`ChatHistory.rename`).
 */
@Service(Service.Level.PROJECT)
@State(name = "AgentChatTitles", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ChatTitles : SimplePersistentStateComponent<ChatTitles.TitlesState>(TitlesState()) {

    class TitlesState : BaseState() {
        /** "agent/sessionId" to the chat's name. */
        var titles by map<String, String>()
    }

    fun title(agent: String, sessionId: String): String? = state.titles[key(agent, sessionId)]

    fun rename(agent: String, sessionId: String, title: String) {
        // A new map through the setter, so the state knows it changed and is saved.
        state.titles = (state.titles + (key(agent, sessionId) to title)).toMutableMap()
    }

    /** [sessions] with the names the user gave them. */
    fun applyTo(sessions: List<SessionInfo>): List<SessionInfo> =
        sessions.map { session -> title(session.agent, session.id)?.let { session.copy(title = it) } ?: session }

    private fun key(agent: String, sessionId: String) = "$agent/$sessionId"

    companion object {
        fun getInstance(project: Project): ChatTitles = project.service()
    }
}
