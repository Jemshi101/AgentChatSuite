package `in`.bleuphoenix.agentchat.ui

import com.google.gson.JsonObject
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import `in`.bleuphoenix.agentchat.agent.AlwaysAllowOption

/**
 * "Always allow" for agents whose permission requests don't offer it (Antigravity's offer only Allow and Deny): the
 * plugin remembers the rule for the project and answers matching requests itself. A rule is `Bash(<command prefix>)`
 * (a simple command starting with it: `git status`, `./gradlew test`…) or `Read` (reading and searching files).
 */
@Service(Service.Level.PROJECT)
@State(name = "AgentChatAllowRules", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class AllowRules : SimplePersistentStateComponent<AllowRules.RulesState>(RulesState()) {

    class RulesState : BaseState() {
        var rules by list<String>()
    }

    val rules: List<String> get() = state.rules.toList()

    fun add(rule: String) {
        if (rule in state.rules) return
        // A new list through the setter, so the change is saved.
        state.rules = (state.rules + rule).toMutableList()
    }

    /** Whether a rule allows [tool] with [input] (the chat's tool name and input, as in a permission request). */
    fun allows(tool: String, input: JsonObject?): Boolean = state.rules.any { matches(it, tool, input) }

    companion object {
        /** The suggestion key that marks an always-allow option as the plugin's own, not the agent's. */
        const val RULE_KEY = "agentChatRule"

        fun getInstance(project: Project): AllowRules = project.service()

        private val READ_TOOLS = setOf("Read", "Grep", "Glob", "LS")

        /** Characters that make a command more than one simple command, or let it do more than its words say. */
        private val COMPOUND = Regex("[;&|<>`\\n]|\\$\\(")

        /** Tools whose second word is the sub-command that says what it does (`git status`, `./gradlew test`). */
        private val SUBCOMMAND_TOOLS = setOf(
            "git", "gradle", "gradlew", "./gradlew", "mvn", "./mvnw", "npm", "npx", "pnpm", "yarn", "flutter", "dart",
            "go", "cargo", "pod", "docker", "kubectl", "swift", "xcodebuild", "adb", "gh", "python", "python3", "pip",
        )

        /**
         * The plugin's always-allow option for a request for [tool] with [input]: commands by their first word, or
         * first two for tools like git; file reads all at once. Null when there's no safe rule (a command with
         * pipes, `;`, `&&` or redirects; edits, which Agent · auto-edit mode allows instead).
         */
        fun optionFor(tool: String, input: JsonObject?): AlwaysAllowOption? {
            val rule = ruleFor(tool, input) ?: return null
            val label = when {
                rule == "Read" -> "Always allow reading"
                else -> "Always allow ${rule.removePrefix("Bash(").removeSuffix(")")}"
            }
            val scope = if (rule == "Read") "Reading and searching files, in this project." else "This command, in this project."
            return AlwaysAllowOption(label, scope, JsonObject().apply { addProperty(RULE_KEY, rule) })
        }

        fun ruleFor(tool: String, input: JsonObject?): String? {
            if (tool in READ_TOOLS) return "Read"
            if (tool != "Bash") return null
            val command = input?.get("command")?.takeIf { it.isJsonPrimitive }?.asString?.trim() ?: return null
            if (command.isEmpty() || COMPOUND.containsMatchIn(command)) return null
            val words = command.split(Regex("\\s+"))
            val prefix = if (words[0] in SUBCOMMAND_TOOLS && words.size > 1 && !words[1].startsWith("-")) "${words[0]} ${words[1]}" else words[0]
            return "Bash($prefix)"
        }

        fun matches(rule: String, tool: String, input: JsonObject?): Boolean {
            if (rule == "Read") return tool in READ_TOOLS
            if (tool != "Bash" || !rule.startsWith("Bash(") || !rule.endsWith(")")) return false
            val prefix = rule.removePrefix("Bash(").removeSuffix(")")
            val command = input?.get("command")?.takeIf { it.isJsonPrimitive }?.asString?.trim() ?: return false
            if (COMPOUND.containsMatchIn(command)) return false
            return command == prefix || command.startsWith("$prefix ")
        }
    }
}
