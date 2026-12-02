package `in`.bleuphoenix.agentchat.agent

import java.io.File

/** What a rules or memory file is to the agent, for the Rules & Memory page. */
enum class RuleKind(val label: String) {
    USER("Rules · all projects"),
    PROJECT("Rules · this project"),
    PARENT("Rules · parent folder"),
    LOCAL("Rules · only you"),
    RULES_FOLDER("Rules folder"),
    INSTRUCTION("Instruction file"),
    MEMORY_INDEX("Memory index"),
    MEMORY("Memory"),
}

/**
 * A file the agent reads at the start of every chat in the project. [exists] is false for the files a rule can be
 * added to but that haven't been created yet; [loaded] is false for CLAUDE.md files the Instruction files setting
 * replaces.
 */
data class RuleFile(val kind: RuleKind, val file: File, val about: String, val exists: Boolean = true, val loaded: Boolean = true)

/**
 * Where an agent other than Claude Code reads its rules: [userFile] and the files in [userFolder] for all projects;
 * [names] in the project and, with [walkUp], in each folder above it up to the repository root; and the files in the
 * project's [folder].
 */
class RuleLayout(
    private val userFile: File?,
    private val names: List<String>,
    private val folder: String?,
    private val walkUp: Boolean,
    /** What the page says about these files. */
    val note: String,
    private val userFolder: File? = null,
) {
    fun list(workDir: String): List<RuleFile> {
        val start = File(workDir).absoluteFile
        val result = mutableListOf<RuleFile>()
        fun add(kind: RuleKind, file: File, always: Boolean = false) {
            if (file.isFile) result += RuleFile(kind, file, RuleFiles.about(file))
            else if (always) result += RuleFile(kind, file, "Not created yet", exists = false)
        }
        userFile?.let { add(RuleKind.USER, it, always = true) }
        userFolder?.takeIf { it.isDirectory }?.listFiles { f -> f.isFile && f.extension == "md" }.orEmpty()
            .sortedBy { it.name }.forEach { add(RuleKind.USER, it) }
        val projectFile = projectFile(start)
        names.forEach { name -> File(start, name).let { add(RuleKind.PROJECT, it, always = it == projectFile) } }
        folder?.let { File(start, it) }?.takeIf { it.isDirectory }?.walkTopDown()
            ?.filter { it.isFile && (it.extension == "md" || it.extension == "mdc") }?.sortedBy { it.path }
            ?.forEach { add(RuleKind.RULES_FOLDER, it) }
        if (walkUp) {
            val root = RuleFiles.gitRoot(start)
            if (root != null && root != start) {
                generateSequence(start.parentFile) { it.parentFile }.takeWhile { it.path.length >= root.path.length }
                    .forEach { parent -> names.forEach { add(RuleKind.PARENT, File(parent, it)) } }
            }
        }
        return result.distinctBy { runCatching { it.file.canonicalPath }.getOrDefault(it.file.path) }
    }

    /** Where Add Rule can write: the project's file, then the one for all projects. */
    fun targets(workDir: String): List<Pair<String, File>> = listOfNotNull(
        projectFile(File(workDir)).let { "This project (${it.name})" to it },
        userFile?.let { "All your projects (${it.path.replace(System.getProperty("user.home"), "~")})" to it },
    )

    /** The project's rules file: the first of [names] that exists, else the first. */
    private fun projectFile(start: File) = names.map { File(start, it) }.firstOrNull { it.isFile } ?: File(start, names.first())

    companion object {
        private val home get() = System.getProperty("user.home")

        val CURSOR = RuleLayout(
            userFile = null,
            names = listOf("AGENTS.md"),
            folder = ".cursor/rules",
            walkUp = false,
            note = "Cursor reads the project's AGENTS.md and the rule files in .cursor/rules (.mdc files, whose " +
                "frontmatter says when each applies). Your rules for all projects are in Cursor's own settings.",
        )

        /**
         * What `copilot instruction list` reports: personal `~/.copilot/copilot-instructions.md` and
         * `~/.copilot/instructions/`; in the repository `.github/copilot-instructions.md`, AGENTS.md, CLAUDE.md,
         * GEMINI.md and the `.instructions.md` files in `.github/instructions`; AGENTS.md in the working folder.
         */
        val COPILOT = RuleLayout(
            userFile = File(home, ".copilot/copilot-instructions.md"),
            userFolder = File(home, ".copilot/instructions"),
            names = listOf(".github/copilot-instructions.md", "AGENTS.md", "CLAUDE.md", "GEMINI.md"),
            folder = ".github/instructions",
            walkUp = true,
            note = "Copilot reads .github/copilot-instructions.md, AGENTS.md, CLAUDE.md, GEMINI.md and " +
                ".github/instructions/*.instructions.md in the repository, AGENTS.md in the working folder, and your " +
                "~/.copilot/copilot-instructions.md and ~/.copilot/instructions for all projects.",
        )

        /**
         * Codex's documented AGENTS.md discovery (not yet checked against a signed-in session): `~/.codex/AGENTS.md`
         * for all projects, and AGENTS.md (or AGENTS.override.md) from the repository root down to the working folder.
         */
        val CODEX = RuleLayout(
            userFile = File(home, ".codex/AGENTS.md"),
            names = listOf("AGENTS.md", "AGENTS.override.md"),
            folder = null,
            walkUp = true,
            note = "Codex reads AGENTS.md (or AGENTS.override.md) in the project and in each folder above it, up to the " +
                "repository root, and ~/.codex/AGENTS.md for all projects.",
        )

        /** From Antigravity's built-in guide (agy-customizations/docs/rules.md). */
        val ANTIGRAVITY = RuleLayout(
            userFile = File(home, ".gemini/GEMINI.md"),
            names = listOf("GEMINI.md", "AGENTS.md"),
            folder = null,
            walkUp = true,
            note = "Antigravity reads GEMINI.md and AGENTS.md in the project and in each folder above it, up to the " +
                "repository root; ~/.gemini/GEMINI.md is for all projects. New chats use changes.",
        )
    }
}

/** What rule and memory files say, and where a project's repository starts. */
object RuleFiles {
    /** The repository root holding [folder] (the nearest folder with a `.git`), or null outside a repository. */
    fun gitRoot(folder: File): File? = generateSequence(folder) { it.parentFile }.firstOrNull { File(it, ".git").exists() }

    /** A file's `description:`, or the first heading or line, and how long the file is. */
    fun about(file: File): String = runCatching {
        val text = file.readText().replace("\r\n", "\n")
        val lines = text.lines()
        val described = if (text.startsWith("---\n")) {
            lines.drop(1).takeWhile { it.trim() != "---" }.firstOrNull { it.trimStart().startsWith("description:") }
                ?.substringAfter(':')?.trim()?.trim('"', '\'')
        } else {
            null
        }
        val first = described ?: lines.asSequence()
            .dropWhileFrontmatter()
            .map { it.trim().removePrefix("#").trim() }
            .firstOrNull { it.isNotEmpty() }
        val count = lines.count { it.isNotBlank() }
        listOfNotNull(first?.let { if (it.length > 120) it.take(119) + "…" else it }, if (count == 1) "1 line" else "$count lines")
            .joinToString(" · ")
    }.getOrDefault("")

    private fun Sequence<String>.dropWhileFrontmatter(): Sequence<String> {
        val list = toList()
        if (list.firstOrNull() != "---") return list.asSequence()
        val end = list.drop(1).indexOfFirst { it.trim() == "---" }
        return if (end < 0) list.asSequence() else list.drop(end + 2).asSequence()
    }
}
