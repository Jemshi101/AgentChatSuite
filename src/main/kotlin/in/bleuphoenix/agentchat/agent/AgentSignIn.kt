package `in`.bleuphoenix.agentchat.agent

import `in`.bleuphoenix.agentchat.ui.SignInText
import java.io.IOException

/**
 * How an agent's CLI signs in from the chat's sign-in card (see `CliLogin`). [command] is null when the CLI isn't
 * installed; [alternative] picks the card's second button (Claude: an Anthropic Console account).
 */
abstract class AgentSignIn(val text: SignInText) {
    abstract fun command(alternative: Boolean): List<String>?

    /** The signed-in account after the command ran ([output] is what it printed), or null when not signed in. */
    abstract fun account(workDir: String, output: String): String?
}

/** The agent won't start a session until it's signed in: the chat shows its sign-in card. */
class SignInRequired(message: String) : IOException(message)
