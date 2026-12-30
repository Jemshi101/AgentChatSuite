package `in`.bleuphoenix.agentchat.settings

import `in`.bleuphoenix.agentchat.cli.CursorCommands
import `in`.bleuphoenix.agentchat.cli.CustomCommands
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** An agent whose commands for all projects can be shared, and its folder in the shared folder. */
enum class SharedAgent(val folder: String, val displayName: String) {
    // Cursor first: its files are written before the copies CursorCommands makes of them (see CommandShare.copy).
    CURSOR("cursor", "Cursor"),
    CLAUDE("claude", "Claude Code"),
    CODEX("codex", "Codex"),
    ANTIGRAVITY("antigravity", "Antigravity"),
}

/**
 * Exports the agents' commands for all projects to a folder (a network share, say) and imports them from one, to use
 * the same commands on several machines. The folder has one subfolder per agent ([SharedAgent.folder]); anything else
 * in it, like a README, is never read or written. [locals] are this machine's folders, null for an agent that isn't
 * here (tests pass their own).
 *
 * Files are copied as they are and nothing is ever deleted, on either side. Subfolders are kept (`team/mr.md` is
 * `/team:mr`); hidden files, macOS's `._` files, links, other files and names a command can't have are skipped. No UI:
 * the Commands page asks which files to copy ([scan], then [copy] with the ones ticked).
 */
class CommandShare(private val locals: Map<SharedAgent, File?> = defaultLocals()) {

    enum class Direction { EXPORT, IMPORT }

    enum class Status { NEW, CHANGED, UNCHANGED }

    /**
     * One command found in [source], to be copied to [target]. For a changed one, [sourceNewer] says which side was
     * edited last, and [sourceText] and [targetText] are the two versions, for a diff.
     */
    class Entry(
        val agent: SharedAgent,
        val name: String,
        val source: File,
        val target: File,
        val targetRoot: File,
        val status: Status,
        val sourceNewer: Boolean = false,
        val sourceText: String = "",
        val targetText: String = "",
    )

    /** What [scan] found; [noAgentFolders] when an import's folder has none of the agents' folders. */
    class Scan(val entries: List<Entry>, val noAgentFolders: Boolean = false)

    class Failure(val entry: Entry, val reason: String)

    class Result(val written: List<Entry>, val failed: List<Failure>)

    /** Every command to copy between [folder] and this machine, by agent then name. Throws when a folder can't be read. */
    fun scan(folder: File, direction: Direction, checkCanceled: () -> Unit = {}): Scan {
        if (direction == Direction.IMPORT && SharedAgent.entries.none { File(folder, it.folder).isDirectory }) {
            return Scan(emptyList(), noAgentFolders = true)
        }
        val entries = SharedAgent.entries.flatMap { agent ->
            val local = locals[agent] ?: return@flatMap emptyList()
            val shared = File(folder, agent.folder)
            val (from, to) = if (direction == Direction.EXPORT) local to shared else shared to local
            commands(from).mapNotNull { (name, source) ->
                checkCanceled()
                val target = CustomCommands.fileFor(to, name)
                if (!inside(target, to)) return@mapNotNull null
                entry(agent, name, source, target, to)
            }
        }
        return Scan(entries)
    }

    /**
     * Copies [entries] (the ticked ones), each through a temporary file in its folder; one that fails doesn't stop the
     * rest. After an import, Cursor's copies are kept from overwriting what was imported (see [keepFromCursorSync]).
     */
    fun copy(entries: List<Entry>, direction: Direction, checkCanceled: () -> Unit = {}): Result {
        val written = mutableListOf<Entry>()
        val failed = mutableListOf<Failure>()
        for (entry in entries.sortedWith(compareBy({ it.agent.ordinal }, { it.name }))) {
            checkCanceled()
            runCatching { write(entry) }
                .onSuccess { written += entry }
                .onFailure { failed += Failure(entry, it.message ?: it.javaClass.simpleName) }
        }
        if (direction == Direction.IMPORT) keepFromCursorSync(written)
        return Result(written, failed)
    }

    private fun entry(agent: SharedAgent, name: String, source: File, target: File, targetRoot: File): Entry {
        if (!target.isFile) return Entry(agent, name, source, target, targetRoot, Status.NEW)
        val sourceText = read(source)
        val targetText = read(target)
        // Only line endings differ: the same command, written on another OS.
        if (normalized(sourceText) == normalized(targetText)) return Entry(agent, name, source, target, targetRoot, Status.UNCHANGED)
        return Entry(
            agent, name, source, target, targetRoot, Status.CHANGED,
            sourceNewer = source.lastModified() > target.lastModified(),
            sourceText = sourceText,
            targetText = targetText,
        )
    }

    private fun write(entry: Entry) {
        if (!inside(entry.target, entry.targetRoot)) error("outside ${entry.targetRoot}")
        val dir = entry.target.parentFile.toPath()
        Files.createDirectories(dir)
        // Hidden, so a scan never takes it for a command.
        val temp = Files.createTempFile(dir, ".agentchat-", ".tmp")
        try {
            Files.copy(entry.source.toPath(), temp, StandardCopyOption.REPLACE_EXISTING)
            try {
                Files.move(temp, entry.target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                // Some network shares can't swap a file in one step.
                Files.move(temp, entry.target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * Cursor's commands are copied to Claude Code's and Antigravity's when the Cursor file is newer
     * ([CursorCommands.sync]). A Cursor command just imported is newer than both: their copies, imported too or kept,
     * get a later time than it, so the next sync leaves them. Only the times change.
     */
    private fun keepFromCursorSync(written: List<Entry>) {
        val cursorFiles = written.filter { it.agent == SharedAgent.CURSOR && ':' !in it.name }
        for (cursor in cursorFiles) {
            val copies = listOfNotNull(
                locals[SharedAgent.CLAUDE]?.let { File(it, "${CursorCommands.claudeName(cursor.name)}.md") },
                locals[SharedAgent.ANTIGRAVITY]?.let { File(it, "${cursor.name}.md") },
            )
            // Two seconds: some shares and disks keep times to the even second.
            val after = cursor.target.lastModified() + 2000
            copies.filter { it.isFile && it.lastModified() < after }.forEach { it.setLastModified(after) }
        }
    }

    companion object {
        private val home get() = File(System.getProperty("user.home"))

        /** This machine's folders; Codex and Antigravity only when they've been run here. */
        fun defaultLocals(): Map<SharedAgent, File?> = mapOf(
            SharedAgent.CURSOR to CursorCommands.cursorDir(),
            SharedAgent.CLAUDE to CustomCommands.userDir(),
            SharedAgent.CODEX to File(home, ".codex").takeIf { it.isDirectory }?.let { File(it, "prompts") },
            SharedAgent.ANTIGRAVITY to File(home, ".gemini/antigravity").takeIf { it.isDirectory }?.let { File(it, "global_workflows") },
        )

        /** The commands in [root], by name: its `.md` files, in subfolders too, without links or hidden files. */
        fun commands(root: File): List<Pair<String, File>> {
            if (!root.isDirectory) return emptyList()
            val base = root.toPath()
            // Not following links: a linked folder isn't walked into.
            return Files.walk(base).use { paths ->
                paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                    .toList()
                    .mapNotNull { path -> name(base, path)?.let { it to path.toFile() } }
                    .sortedBy { it.first.lowercase() }
            }
        }

        /** `team/mr.md` → `team:mr`; null for a hidden or `._` file, one in a hidden folder, or another kind of file. */
        private fun name(base: Path, path: Path): String? {
            val parts = base.relativize(path).map { it.toString() }
            if (parts.any { it.startsWith(".") }) return null
            val last = parts.last()
            if (!last.endsWith(".md")) return null
            val name = (parts.dropLast(1) + last.removeSuffix(".md")).joinToString(":")
            return name.takeIf(CustomCommands::validName)
        }

        private fun inside(file: File, root: File): Boolean =
            file.toPath().toAbsolutePath().normalize().startsWith(root.toPath().toAbsolutePath().normalize())

        private fun read(file: File) = String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)

        private fun normalized(text: String) = text.replace("\r\n", "\n")
    }
}
