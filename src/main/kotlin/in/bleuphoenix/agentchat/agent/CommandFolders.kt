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
    /** [name] in one of the `PATH`'s folders. */
    fun findInPath(name: String, path: String? = System.getenv("PATH")): String? = path.orEmpty()
        .split(File.pathSeparatorChar)
        .filter { it.isNotBlank() }
        .map { File(it.trim().removeSurrounding("\""), name) }
        .firstOrNull { it.isFile && it.canExecute() }?.path
}
