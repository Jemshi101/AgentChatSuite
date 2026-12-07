package `in`.bleuphoenix.agentchat.agent.acp

import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.AgentSession

/** An agent spoken to over ACP; [profile] says how it differs from the others. */
class AcpBackend(val profile: AcpProfile) : AgentBackend {
    override val id get() = profile.id
    override val displayName get() = profile.displayName

    override fun executable() = profile.executable()
    override fun findExecutable() = profile.findExecutable()
    override val installHint get() = profile.installHint
    override val installCommand get() = profile.installCommand

    override fun newSession(workDir: String, listener: AgentSession.Listener): AgentSession = AcpSession(profile, workDir, listener)

    override fun history(projectPath: String) = AcpHistory(profile).list(projectPath)

    override val signIn get() = profile.signIn

    override val mcpStore get() = profile.mcpStore

    override val commandFolders get() = profile.commandFolders

    override val ruleLayout get() = profile.ruleLayout

    override val oneShot get() = profile.oneShot
}
