package `in`.bleuphoenix.agentchat.agent

/**
 * How an agent's CLI is installed: the shell command its makers give, for macOS and Linux ([posix]) and Windows
 * ([windows], PowerShell); null where the plugin can't run an installer for that system. [needsNpm] when it's an npm
 * package, so Node.js must be installed first.
 */
data class InstallCommand(val posix: String?, val windows: String?, val needsNpm: Boolean = false) {
    fun command(onWindows: Boolean): String? = if (onWindows) windows else posix
}

/**
 * The executable paths set in Settings for each agent, by agent id (null or blank: find it). The settings set
 * [configured], so this package doesn't depend on them.
 */
object AgentPaths {
    @Volatile
    var configured: (agentId: String) -> String? = { null }
}
