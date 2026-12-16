package `in`.bleuphoenix.agentchat.review

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.util.ExecUtil
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Committed files deleted in the working tree, so a turn's deletions (`rm`, `git rm`, an agent's delete tool) of files
 * the agent never edited can be reviewed too: their text before comes from git. Blocking: call off the EDT.
 */
object GitDeletions {

    /** At most this many of a turn's deletions are put up for review. */
    const val MAX_FILES = 50

    /** Absolute paths of the files deleted since HEAD in [dir]'s repository, or null outside a git repository. */
    fun deleted(dir: File): Set<String>? {
        val top = topLevel(dir) ?: return null
        val output = git(dir, "diff", "--name-only", "--diff-filter=D", "-z", "HEAD") ?: return null
        return output.split('\u0000').filter { it.isNotEmpty() }.map { File(top, it).path }.toSet()
    }

    /** [path]'s text in the index, or at HEAD once `git rm` took it out of the index; null if git has neither. */
    fun original(dir: File, path: String): String? {
        val top = topLevel(dir) ?: return null
        val relative = runCatching { File(top).toPath().relativize(File(path).toPath()) }.getOrNull()
            ?.joinToString("/") ?: return null
        if (relative.startsWith("..")) return null
        return git(dir, "show", ":$relative") ?: git(dir, "show", "HEAD:$relative")
    }

    private fun topLevel(dir: File): String? = git(dir, "rev-parse", "--show-toplevel")?.trim()?.takeIf { it.isNotEmpty() }

    private fun git(dir: File, vararg args: String): String? = runCatching {
        val command = GeneralCommandLine("git", *args).withWorkDirectory(dir).withCharset(StandardCharsets.UTF_8)
        val output = ExecUtil.execAndGetOutput(command, 5_000)
        output.stdout.takeIf { output.exitCode == 0 && !output.isTimeout }
    }.getOrNull()
}
