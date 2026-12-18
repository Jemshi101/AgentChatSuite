package `in`.bleuphoenix.agentchat.ui

import com.google.gson.JsonObject

/**
 * A short label for a shell command's card, so a long chained command reads at a glance. The agent's own
 * description of the call when it gives one (Claude's and Gemini's `description`); otherwise the programs the command
 * runs, with their subcommand: `git branch -vv | grep x; git push -u origin y` → "git branch · grep · git push".
 */
object CommandLabel {
    private val DESCRIPTION_KEYS = listOf("description", "Description", "explanation", "Explanation")

    fun of(input: JsonObject?, command: String): String {
        description(input)?.let { return it }
        return programs(command)
    }

    private fun description(input: JsonObject?): String? = DESCRIPTION_KEYS.firstNotNullOfOrNull { key ->
        input?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Each part of the command, split on `;` `&&` `||` `|` and newlines outside quotes, as "program subcommand". */
    fun programs(command: String): String {
        val labels = parts(command).mapNotNull(::label).distinct()
        return when {
            labels.isEmpty() -> command.trim()
            labels.size > MAX_PARTS -> (labels.take(MAX_PARTS) + "+${labels.size - MAX_PARTS} more").joinToString(" · ")
            else -> labels.joinToString(" · ")
        }
    }

    private fun parts(command: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < command.length) {
            val c = command[i]
            when {
                quote != null -> {
                    if (c == quote) quote = null
                    current.append(c)
                }
                c == '\'' || c == '"' -> {
                    quote = c
                    current.append(c)
                }
                c == '\\' && i + 1 < command.length && command[i + 1] != '\n' -> {
                    current.append(c).append(command[i + 1])
                    i++
                }
                c == ';' || c == '|' || c == '&' || c == '\n' -> {
                    // `2>&1` and `&>` redirect; they don't start a new command.
                    val redirect = c == '&' && (current.endsWith(">") || command.getOrNull(i + 1) == '>')
                    if (redirect) current.append(c) else if (current.isNotBlank()) {
                        parts += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
            i++
        }
        if (current.isNotBlank()) parts += current.toString()
        return parts
    }

    private fun label(part: String): String? {
        val words = part.trim().trimStart('(', '{').split(Regex("\\s+")).filter { it.isNotEmpty() }
            // Leading `VAR=value` assignments and wrappers like `sudo` or `time` aren't the program.
            .dropWhile { ASSIGNMENT.matches(it) || it in WRAPPERS }
        val program = words.firstOrNull()?.trim('"', '\'')?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
        if (program.isEmpty() || program.startsWith("-")) return null
        val sub = words.getOrNull(1)?.takeIf { program.lowercase() in WITH_SUBCOMMAND && SUBCOMMAND.matches(it) }
        // `npm run build` says more than `npm run`.
        val script = words.getOrNull(2)?.takeIf { sub == "run" && SUBCOMMAND.matches(it) }
        return listOfNotNull(program, sub, script).joinToString(" ")
    }

    private const val MAX_PARTS = 4
    private val ASSIGNMENT = Regex("[A-Za-z_][A-Za-z0-9_]*=.*")
    private val SUBCOMMAND = Regex("[a-z][a-z0-9:_-]*")
    private val WRAPPERS = setOf("sudo", "time", "nohup", "env", "exec", "command", "then", "do", "else", "!")
    private val WITH_SUBCOMMAND = setOf(
        "git", "gh", "glab", "flutter", "dart", "npm", "pnpm", "yarn", "npx", "bun", "cargo", "go", "docker", "kubectl",
        "adb", "pod", "brew", "pip", "pip3", "swift", "dotnet", "terraform", "gcloud", "aws", "az", "fvm", "melos",
        "./gradlew", "gradlew", "gradlew.bat", "gradle",
    )
}
