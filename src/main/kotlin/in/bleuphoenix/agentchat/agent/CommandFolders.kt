package `in`.bleuphoenix.agentchat.agent

import java.io.File

/**
 * Where an agent keeps its custom commands, as `.md` files: [projectSubdir] in the project, [userDir] for all
 * projects. Cursor's are in the same format as Claude Code's (whose folders are `CustomCommands.FOLDERS`).
 */
class CommandFolders(val projectSubdir: String, val userDir: () -> File) {
    companion object {
        val CURSOR = CommandFolders(".cursor/commands") { File(System.getProperty("user.home"), ".cursor/commands") }
    }
}

/** Finding an agent's executable the way a shell does. */
object Executables {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /**
     * [name] in one of the `PATH`'s folders. On Windows also with the extensions a shell tries (`agent.cmd` from an
     * npm or script install, `agy.exe`).
     */
    fun findInPath(name: String, path: String? = System.getenv("PATH"), onWindows: Boolean = windows): String? {
        val names = if (onWindows && '.' !in name) listOf("$name.exe", "$name.cmd", "$name.bat", name) else listOf(name)
        return path.orEmpty()
            .split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .flatMap { dir -> names.map { File(dir.trim().removeSurrounding("\""), it) } }
            .firstOrNull { it.isFile && (onWindows || it.canExecute()) }?.path
    }
}
