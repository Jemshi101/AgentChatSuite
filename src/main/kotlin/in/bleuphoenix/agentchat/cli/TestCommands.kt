package `in`.bleuphoenix.agentchat.cli

import java.io.File

/**
 * Commands that run the project's tests or code analysis (Settings: Run tests and code analysis without asking):
 * Gradle test, check, lint and compile tasks, `flutter test`, `npm test`, `pytest`, `go test`, `cargo clippy`…, with
 * no options that load other code or upload anything (`--init-script`, `--scan`, `-P`…).
 *
 * The command around them is read as [ReadOnlyCommands] and [PowerShellReadOnly] read commands, so the usual shapes
 * pass: `cd app && flutter test`, `./gradlew test 2>&1 | tail -50`, `flutter test | Select-String FAIL`, a look at the
 * logs after. Anything else in it must only read, as without tests.
 */
object TestCommands {

    fun isTestOrAnalysis(command: String, projectDir: File): Boolean =
        ReadOnlyCommands.isReadOnlyInside(command, projectDir, tests = true) ||
            PowerShellReadOnly.isReadOnlyInside(command, projectDir, tests = true)

    /** Whether [program] (its name, without a folder) with [args] runs tests or analysis. */
    fun runsTests(program: String, args: List<String>): Boolean =
        when (program.substringAfterLast('/').substringAfterLast('\\')) {
            "gradlew", "gradlew.bat", "gradle" -> gradle(args)
            "mvnw", "mvn" -> args.isNotEmpty() && args.all { it in MAVEN_GOALS || it in setOf("-q", "--quiet", "-o", "--offline", "-B", "--batch-mode") || it.startsWith("-Dtest=") }
            "flutter" -> args.firstOrNull() in setOf("test", "analyze") && args.none { it.startsWith("--update-goldens") }
            "dart" -> args.firstOrNull() in setOf("test", "analyze") || (args.firstOrNull() == "format" && "--set-exit-if-changed" in args && "--output=none" in args)
            "npm", "pnpm", "yarn" -> script(args)
            "npx" -> (args.firstOrNull() == "tsc" && "--noEmit" in args) || (args.firstOrNull() in setOf("jest", "vitest", "eslint") && args.none { it.startsWith("--fix") || it == "-u" || it.startsWith("--update") })
            "pytest" -> true
            "python", "python3" -> args.size >= 2 && args[0] == "-m" && (args[1] in setOf("pytest", "unittest", "mypy") || (args[1] == "ruff" && args.getOrNull(2) == "check" && args.none { it == "--fix" }))
            "go" -> args.firstOrNull() in setOf("test", "vet")
            "cargo" -> args.firstOrNull() in setOf("test", "check", "clippy") && args.none { it == "--fix" }
            "swift" -> args.firstOrNull() == "test"
            "xcodebuild" -> args.any { it == "test" || it == "analyze" } && args.none { it in setOf("archive", "install", "-exportArchive") }
            else -> false
        }

    /** Gradle: test, check, lint, compile and assemble tasks with output and test-filter options only. */
    private fun gradle(args: List<String>): Boolean {
        var tasks = 0
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            when {
                arg in GRADLE_FLAGS || GRADLE_FLAG_VALUES.any { arg.startsWith("$it=") } -> Unit
                arg in GRADLE_FLAG_VALUES -> i++ // its value
                arg.startsWith("-") -> return false
                GRADLE_TASK.matches(arg.substringAfterLast(':')) -> tasks++
                else -> return false
            }
            i++
        }
        return tasks > 0 || "--version" in args
    }

    /** `npm test`, `npm run lint`… and the same with pnpm and yarn. */
    private fun script(args: List<String>): Boolean {
        val name = if (args.firstOrNull() == "run") args.getOrNull(1) else args.firstOrNull()
        return name != null && SCRIPT.matches(name) && args.none { it.startsWith("--fix") || it == "-u" }
    }

    /** Task names, after the last `:` (`:app:testDebugUnitTest`). */
    private val GRADLE_TASK = Regex(
        "(?i)(test\\w*|\\w*Test|\\w*Tests|check|\\w*Check|lint\\w*|detekt\\w*|ktlint\\w*|spotlessCheck|compile\\w*|" +
            "assemble\\w*|build|testClasses|connected\\w*AndroidTest|dependencies|tasks|help)",
    )

    private val GRADLE_FLAGS = setOf(
        "-q", "--quiet", "-i", "--info", "-d", "--debug", "-s", "--stacktrace", "-S", "--full-stacktrace", "-w", "--warn",
        "--offline", "--continue", "--no-daemon", "--daemon", "--rerun-tasks", "--rerun", "--parallel", "--no-parallel",
        "--build-cache", "--no-build-cache", "--configuration-cache", "--no-configuration-cache", "--dry-run", "-m",
        "--version", "-v", "--fail-fast",
    )

    /** Options that take a value, as the next word or after `=`. */
    private val GRADLE_FLAG_VALUES = setOf("--tests", "-x", "--exclude-task", "--console", "--warning-mode", "--max-workers")

    private val MAVEN_GOALS = setOf("test", "verify", "compile", "test-compile", "validate", "checkstyle:check", "spotbugs:check")

    private val SCRIPT = Regex("(?i)(test|tests|test:\\S+|lint|lint:\\S+|typecheck|type-check|check|analyze)")
}
