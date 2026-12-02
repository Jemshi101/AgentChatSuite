package `in`.bleuphoenix.agentchat.agent.acp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.diagnostic.logger
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.arr
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.obj
import `in`.bleuphoenix.agentchat.agent.acp.AcpTranslator.Companion.str
import `in`.bleuphoenix.agentchat.agent.SessionInfo
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * An ACP agent's past chats, from `session/list` in a short-lived process. Antigravity lists every folder's
 * sessions, so only [list]'s project's are kept. Blocks: call off the EDT.
 */
class AcpHistory(private val profile: AcpProfile) {

    fun list(projectPath: String): List<SessionInfo> {
        val executable = profile.executable() ?: return emptyList()
        val commandLine = GeneralCommandLine(listOf(executable) + profile.arguments)
            .withWorkDirectory(projectPath)
            .withCharset(StandardCharsets.UTF_8)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        val connection = runCatching { AcpConnection(commandLine, IGNORE) }.getOrElse {
            LOG.info("Couldn't start ${profile.displayName} for its history: ${it.message}")
            return emptyList()
        }
        return try {
            val init = connection.call("initialize", AcpSession.initializeParams(), TIMEOUT_SECONDS).asJsonObject
            if (init.obj("agentCapabilities")?.obj("sessionCapabilities")?.obj("list") == null) return emptyList()
            // Codex matches the resolved path (/private/var/… on macOS), others may match the path as given: ask both.
            listOf(canonical(projectPath), projectPath).distinct().flatMap { cwd ->
                val result = connection.call("session/list", JsonObject().apply { addProperty("cwd", cwd) }, TIMEOUT_SECONDS)
                sessions(result.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject(), projectPath, profile.id)
            }.distinctBy { it.id }.sortedByDescending { it.updated }
        } catch (e: Exception) {
            LOG.info("${profile.displayName} didn't list its sessions: ${e.message}")
            emptyList()
        } finally {
            connection.close()
        }
    }

    companion object {
        private val LOG = logger<AcpHistory>()
        private const val TIMEOUT_SECONDS = 30L

        private val IGNORE = object : AcpConnection.Handler {
            override fun onNotification(method: String, params: JsonObject) = Unit
            override fun onRequest(id: JsonElement, method: String, params: JsonObject) = Unit
            override fun onExit(exitCode: Int, stderr: String) = Unit
        }

        /** The sessions in a `session/list` result that ran in [projectPath], newest first. */
        fun sessions(result: JsonObject, projectPath: String, agent: String): List<SessionInfo> {
            val project = canonical(projectPath)
            return result.arr("sessions").orEmptyObjects()
                .filter { session -> session.str("cwd")?.let(::canonical) == project }
                .mapNotNull { session ->
                    val id = session.str("sessionId") ?: return@mapNotNull null
                    val updated = session.str("updatedAt")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
                    SessionInfo(id, null, session.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled chat", updated, agent)
                }
                .sortedByDescending { it.updated }
        }

        // macOS reports temporary folders both as /var/… and /private/var/….
        private fun canonical(path: String) = runCatching { File(path).canonicalPath }.getOrDefault(path)

        private fun JsonArray?.orEmptyObjects(): List<JsonObject> =
            this?.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }.orEmpty()
    }
}
