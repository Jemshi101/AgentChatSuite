package `in`.bleuphoenix.agentchat.cli

import java.io.File

/**
 * Read-only PowerShell scripts inside the project, as agents run them on Windows (Antigravity's
 * `$files = Get-ChildItem -Path $root -Recurse | …; Select-String -Path $files.FullName -Pattern "…" | ForEach-Object { … }`).
 *
 * Every command must be a cmdlet that only lists, reads, filters or prints; every method a string method (`Replace`,
 * `Trim`…); every path a reading cmdlet gets must be in the project ([ReadOnlyCommands.isReadableInside]), also through
 * a variable set earlier in the script. Code in `"$(…)"` is checked the same way. `Set-Location` may only move within the
 * project. Programs (`git status`, `flutter --version`) are judged as [ReadOnlyCommands] judges them in a shell.
 * Redirection, `&`, `.` sourcing, `[Type]::` calls, hashtables, other methods and other cmdlets mean it asks.
 */
object PowerShellReadOnly {

    private const val MAX_LENGTH = 8_000

    /** [tests]: test and analysis commands ([TestCommands]) are allowed too. */
    fun isReadOnlyInside(command: String, root: File, tests: Boolean = false): Boolean {
        if (command.isBlank() || command.length > MAX_LENGTH) return false
        return try {
            Checker(root, tests).check(Lexer(command).tokens())
            true
        } catch (_: Refused) {
            false
        }
    }

    private class Refused : Exception()

    private fun refuse(): Nothing = throw Refused()

    // ---- Tokens -------------------------------------------------------------------------------------------------

    private sealed interface Token

    /** A string: [value] as written between the quotes; [code] the `$(…)` parts of a double-quoted one. */
    private data class Str(val value: String, val code: List<List<Token>>, val variables: List<String>) : Token

    /** `$name`, `$name.Prop.Prop` or `$_…`: [name] lower-cased, [method] when the last part is called. */
    private data class Var(val name: String, val scoped: Boolean, val method: String?) : Token

    /** A bare word: a cmdlet, a parameter (`-Path`), a number or a path. */
    private data class Word(val text: String) : Token

    /** `.Prop` after `)`, [method] when it's called. */
    private data class Member(val method: String?) : Token

    /** `|`, `;`, newline (as `;`), `{`, `}`, `(`, `)`, `=`, `,`, `&&`, `||`. */
    private data class Op(val text: String) : Token

    private class Lexer(private val text: String) {
        private var i = 0

        fun tokens(): List<Token> {
            val out = mutableListOf<Token>()
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\r' || c == ' ' || c == '\t' -> i++
                    c == '\n' -> { out += Op(";"); i++ }
                    // A backtick outside a string only continues a line.
                    c == '`' -> { i++; if (i < text.length && (text[i] == '\n' || text[i] == '\r')) i++ else refuse() }
                    c == '#' -> while (i < text.length && text[i] != '\n') i++
                    // 2>&1 and *>&1 only merge the output streams; any other redirection writes somewhere.
                    (c == '2' || c == '*') && text.startsWith(">&1", i + 1) && (i == 0 || text[i - 1].isWhitespace()) &&
                        text.getOrNull(i + 4)?.let { it.isWhitespace() || it in "|;)}" } != false -> i += 4
                    c == '\'' -> out += single()
                    c == '"' -> out += double()
                    c == '$' && text.getOrNull(i + 1) == '(' -> { out += Op("("); i += 2 }
                    c == '$' -> out += variable()
                    c == '@' && text.getOrNull(i + 1) == '(' -> { out += Op("("); i += 2 }
                    c == '&' && text.getOrNull(i + 1) == '&' -> { out += Op("&&"); i += 2 }
                    c == '|' && text.getOrNull(i + 1) == '|' -> { out += Op("||"); i += 2 }
                    c == '.' && i > 0 && text[i - 1] == ')' -> out += member()
                    c in "|;{}(),=" -> { out += Op(c.toString()); i++ }
                    // Redirection, call operator, hashtables, types and static calls, here-strings.
                    c in "<>&@[]:" -> refuse()
                    else -> out += word()
                }
            }
            return out
        }

        private fun single(): Str {
            val start = ++i
            val value = StringBuilder()
            while (true) {
                if (i >= text.length) refuse()
                if (text[i] == '\'') {
                    if (text.getOrNull(i + 1) == '\'') { value.append('\''); i += 2; continue }
                    break
                }
                value.append(text[i++])
            }
            i++
            return Str(value.toString(), emptyList(), emptyList()).also { if (start > text.length) refuse() }
        }

        /** A double-quoted string: its `$(…)` parts are code, `$name` its variables; a backtick escapes. */
        private fun double(): Str {
            i++
            val value = StringBuilder()
            val code = mutableListOf<List<Token>>()
            val variables = mutableListOf<String>()
            while (true) {
                if (i >= text.length) refuse()
                val c = text[i]
                when {
                    c == '"' && text.getOrNull(i + 1) == '"' -> { value.append('"'); i += 2 }
                    c == '"' -> { i++; break }
                    c == '`' -> { i += 2 }
                    c == '$' && text.getOrNull(i + 1) == '(' -> {
                        val end = closing(i + 1)
                        code += Lexer(text.substring(i + 2, end)).tokens()
                        i = end + 1
                    }
                    c == '$' && text.getOrNull(i + 1)?.let { it.isLetterOrDigit() || it == '_' } == true -> {
                        var j = i + 1
                        while (j < text.length && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                        if (text.getOrNull(j) == ':' && text.getOrNull(j + 1)?.isLetter() == true) refuse() // $env:X…
                        variables += text.substring(i + 1, j).lowercase()
                        value.append(text, i, j)
                        i = j
                    }
                    c == '$' && text.getOrNull(i + 1) == '{' -> refuse()
                    else -> { value.append(c); i++ }
                }
            }
            return Str(value.toString(), code, variables)
        }

        /** The `)` closing the `(` at [open], skipping strings. */
        private fun closing(open: Int): Int {
            var depth = 0
            var j = open
            var quote: Char? = null
            while (j < text.length) {
                val c = text[j]
                when {
                    quote != null -> if (c == quote) quote = null
                    c == '\'' || c == '"' -> quote = c
                    c == '(' -> depth++
                    c == ')' -> { depth--; if (depth == 0) return j }
                }
                j++
            }
            refuse()
        }

        private fun variable(): Var {
            i++
            val start = i
            while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '?')) i++
            var name = text.substring(start, i).lowercase()
            if (name.isEmpty()) refuse()
            var scoped = false
            if (text.getOrNull(i) == ':' && text.getOrNull(i + 1)?.isLetter() == true) {
                // $env:NAME and the like: readable, but never a variable the script set.
                scoped = true
                i++
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                name = "$name:"
            }
            var method: String? = null
            while (text.getOrNull(i) == '.' && text.getOrNull(i + 1)?.let { it.isLetter() || it == '_' } == true) {
                i++
                val part = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                if (text.getOrNull(i) == '(') { method = text.substring(part, i); break }
            }
            return Var(name, scoped, method)
        }

        private fun member(): Member {
            i++
            val part = i
            while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
            if (i == part) refuse()
            return Member(text.substring(part, i).takeIf { text.getOrNull(i) == '(' })
        }

        private fun word(): Word {
            val start = i
            while (i < text.length && text[i] !in " \t\r\n|;{}(),=\"'$&<>`#" && !(text[i] == '.' && text.getOrNull(i - 1) == ')')) i++
            if (i == start) refuse()
            return Word(text.substring(start, i))
        }
    }

    // ---- Checking -----------------------------------------------------------------------------------------------

    private class Checker(private val root: File, private val tests: Boolean) {
        /** Variables the script set to something in the project: safe to read files from. */
        private val inside = mutableSetOf("_", "psitem", "pwd")

        fun check(tokens: List<Token>) {
            var commandPosition = true
            var cmdlet: String? = null
            var pathNext = false
            // Set-Location without a path goes home (or back, with `-`): only a path in the project is allowed.
            var needsPath = false
            var index = 0
            while (index < tokens.size) {
                val token = tokens[index]
                when (token) {
                    is Op -> {
                        if (needsPath) refuse()
                        pathNext = false
                        when (token.text) {
                            "|", ";", "{", "(", "&&", "||", "," -> { commandPosition = token.text != ","; if (token.text != ",") cmdlet = null }
                            "}", ")" -> { commandPosition = false; cmdlet = null }
                            "=" -> refuse() // only after a variable, handled there
                        }
                    }
                    is Str -> {
                        token.code.forEach(::check)
                        if (pathNext || cmdlet in READS_POSITIONAL_PATH) { pathOk(token); needsPath = false }
                        pathNext = false
                        commandPosition = false
                    }
                    is Var -> {
                        token.method?.let { if (it.lowercase() !in STRING_METHODS) refuse() }
                        if (tokens.getOrNull(index + 1) == Op("=")) {
                            assign(token, tokens, index + 2)
                            index += 2
                            commandPosition = true
                            continue
                        }
                        if (pathNext || cmdlet in READS_POSITIONAL_PATH) { if (token.name !in inside) refuse(); needsPath = false }
                        pathNext = false
                        commandPosition = false
                    }
                    is Member -> token.method?.let { if (it.lowercase() !in STRING_METHODS) refuse() }
                    is Word -> {
                        val word = token.text.lowercase()
                        when {
                            commandPosition && word !in CMDLETS && word !in KEYWORDS && word.toDoubleOrNull() == null -> {
                                index = program(tokens, index)
                                commandPosition = false
                                cmdlet = null
                                continue
                            }
                            commandPosition -> {
                                cmdlet = word.takeIf { it in CMDLETS }
                                needsPath = word in LOCATION_CMDLETS
                                commandPosition = word in KEYWORDS
                            }
                            cmdlet in LOCATION_CMDLETS && (word == "-" || word == "+") -> refuse()
                            word.startsWith("-") -> pathNext = word.removeSuffix(":") in PATH_PARAMETERS
                            // Any other cmdlet named as a word is refused too, wherever it is.
                            Regex("[a-z]+-[a-z]+").matches(word) && word !in CMDLETS -> refuse()
                            pathNext || cmdlet in READS_POSITIONAL_PATH -> {
                                if (!inside(token.text)) refuse()
                                pathNext = false
                                needsPath = false
                            }
                        }
                    }
                }
                index++
            }
            if (needsPath) refuse()
        }

        /**
         * A program run from the script (`git status --short`), up to the end of its command: judged by
         * [ReadOnlyCommands] with the same arguments, which must be plain text. Returns the index after it.
         */
        private fun program(tokens: List<Token>, start: Int): Int {
            // Text piped into a program could be code it runs (`… | python3 -`).
            if (tokens.getOrNull(start - 1) == Op("|")) refuse()
            // A program on the PATH, or one in the current folder (.\gradlew.bat), which the checker finds in the project.
            val name = (tokens[start] as Word).text.lowercase().removeSuffix(".exe").replace('\\', '/')
            if (!Regex("(\\./)?[a-z][a-z0-9_.-]*").matches(name)) refuse()
            val args = mutableListOf<String>()
            var glue = false
            var index = start + 1
            while (index < tokens.size) {
                val token = tokens[index]
                val text = when (token) {
                    is Op -> when (token.text) {
                        ";", "|", "&&", "||", "}", ")" -> break
                        // --format=%H: the lexer splits at `=`.
                        "=" -> { if (args.isEmpty()) refuse(); args[args.lastIndex] += "="; glue = true; index++; continue }
                        else -> refuse()
                    }
                    is Word -> token.text.also { if (it == "--%") refuse() }
                    is Str -> token.value.also { if (token.code.isNotEmpty() || token.variables.isNotEmpty()) refuse() }
                    else -> refuse()
                }
                if (glue) args[args.lastIndex] += text else args += text
                glue = false
                index++
            }
            val command = (listOf(name) + args.map { "'" + it.replace("'", "'\\''") + "'" }).joinToString(" ")
            if (!ReadOnlyCommands.isReadOnlyInside(command, root, tests = tests)) refuse()
            return index
        }

        /** `$name = …`: checked as code; [name] is in the project when what it's set to is. */
        private fun assign(target: Var, tokens: List<Token>, from: Int) {
            if (target.scoped || target.method != null) refuse()
            val end = (from until tokens.size).firstOrNull { tokens[it] == Op(";") } ?: tokens.size
            val value = tokens.subList(from, end)
            val first = value.firstOrNull() ?: refuse()
            val inProject = when (first) {
                is Str -> first.code.isEmpty() && first.variables.isEmpty() && value.size == 1 && inside(first.value)
                is Word -> first.text.lowercase() in CMDLETS
                is Var -> value.filterIsInstance<Var>().all { it.name in inside }
                else -> false
            }
            if (inProject) inside += target.name.removeSuffix(":") else inside -= target.name
        }

        private fun pathOk(path: Str) {
            if (path.code.isNotEmpty()) refuse()
            if (path.variables.any { it !in inside }) refuse()
            // "$root\lib" is judged by its variable, already checked.
            if (path.variables.isEmpty() && !inside(path.value)) refuse()
        }

        private fun inside(path: String): Boolean {
            val trimmed = path.trim()
            if (trimmed.isEmpty()) return true
            // Wildcards are judged by the folder before them.
            val folder = trimmed.substringBefore('*').substringBefore('?').ifEmpty { "." }
            return ReadOnlyCommands.isReadableInside(folder, root)
        }
    }

    /** Cmdlets (and their usual aliases) that only list, read, filter, sort and print. */
    private val CMDLETS = setOf(
        "get-childitem", "gci", "ls", "dir", "get-content", "gc", "cat", "type", "get-item", "gi", "test-path",
        "resolve-path", "rvpa", "split-path", "join-path", "get-location", "gl", "pwd", "select-object", "select",
        "where-object", "where", "?", "foreach-object", "%", "sort-object", "sort", "measure-object", "measure",
        "select-string", "sls", "format-table", "ft", "format-list", "fl", "format-wide", "fw", "out-string",
        "out-host", "write-host", "write-output", "echo", "group-object", "group", "get-itemproperty", "gp",
        "get-filehash", "compare-object", "get-unique", "gu", "convertto-json", "convertfrom-json", "get-date",
        "get-command", "gcm", "get-help", "set-location", "sl", "cd", "chdir", "push-location", "pushd",
        "pop-location", "popd",
    )

    /** Cmdlets that move the script's location: only within the project, so later relative paths stay in it. */
    private val LOCATION_CMDLETS = setOf("set-location", "sl", "cd", "chdir", "push-location", "pushd")

    private val KEYWORDS = setOf("foreach", "if", "else", "elseif", "in")

    /** Parameters whose value is a file or folder. */
    private val PATH_PARAMETERS = setOf("-path", "-literalpath", "-lp", "-pspath", "-childpath")

    /** Cmdlets whose positional arguments are paths (other words they take, such as -Depth's 2, are relative too). */
    private val READS_POSITIONAL_PATH = setOf(
        "get-childitem", "gci", "ls", "dir", "get-content", "gc", "cat", "type", "get-item", "gi", "test-path",
        "resolve-path", "rvpa", "get-itemproperty", "gp", "get-filehash",
    ) + LOCATION_CMDLETS

    /** String methods: they only compute text. */
    private val STRING_METHODS = setOf(
        "replace", "trim", "trimstart", "trimend", "substring", "tolower", "toupper", "tolowerinvariant",
        "toupperinvariant", "split", "startswith", "endswith", "contains", "indexof", "lastindexof", "padleft",
        "padright", "tostring", "equals",
    )
}
