package `in`.bleuphoenix.agentchat.backends

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.SystemInfo
import `in`.bleuphoenix.agentchat.agent.AgentBackend
import `in`.bleuphoenix.agentchat.agent.Executables
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Installs an agent's CLI from the plugin: the install command its makers give ([AgentBackend.installCommand]), run
 * in a shell after the user agrees to it, with progress, then checks the CLI is found.
 */
object AgentInstaller {

    private val LOG = logger<AgentInstaller>()
    private const val TIMEOUT_MINUTES = 15L
    private const val NOTIFICATIONS = "Agent Chat: Install"

    /** The command that installs [agent] on this system; null when it has to be installed by hand here. */
    fun command(agent: AgentBackend): String? = agent.installCommand?.command(SystemInfo.isWindows)

    /**
     * Asks, then installs [agent] in the background; [done] gets, on the EDT, whether its CLI is found afterwards
     * (false when the user cancels). Call on the EDT, outside a Compose click handler (it opens a dialog).
     */
    fun install(project: Project?, agent: AgentBackend, done: (Boolean) -> Unit = {}) {
        val command = command(agent) ?: run {
            Messages.showInfoMessage(project, agent.installHint, "Install ${agent.displayName}")
            done(false)
            return
        }
        if (agent.installCommand?.needsNpm == true && npm() == null) {
            Messages.showErrorDialog(
                project,
                "${agent.displayName} is installed with npm, which comes with Node.js. Install Node.js from nodejs.org " +
                    "(or with Homebrew: brew install node), then try again.",
                "Install ${agent.displayName}",
            )
            done(false)
            return
        }
        val agreed = Messages.showOkCancelDialog(
            project,
            "Agent Chat Suite will install ${agent.displayName} by running its installer:\n\n$command\n\n" +
                "It takes a minute or two. Afterwards, sign in from the chat when it asks.",
            "Install ${agent.displayName}",
            "Install",
            Messages.getCancelButton(),
            Messages.getQuestionIcon(),
        ) == Messages.OK
        if (!agreed) {
            done(false)
            return
        }
        val title = "Installing ${agent.displayName}"
        val task = object : Task.Backgroundable(project, "$title…", true) {
            private var output = ""
            private var exitCode = -1

            override fun run(indicator: ProgressIndicator) {
                indicator.isIndeterminate = true
                val (code, text) = run(command, indicator)
                exitCode = code
                output = text
            }

            override fun onSuccess() {
                val installed = agent.isInstalled()
                LOG.info("$title: exit $exitCode, installed $installed")
                when {
                    installed -> notify(project, "${agent.displayName} is installed", "Start a chat with it; sign in when it asks.", NotificationType.INFORMATION)
                    exitCode == 0 -> notify(
                        project,
                        "${agent.displayName} was installed, but its CLI wasn't found",
                        "Set its path in Settings → Tools → Agent Chat Suite → Agents.",
                        NotificationType.WARNING,
                    )
                    else -> notify(project, "Couldn't install ${agent.displayName}", failure(command, output), NotificationType.ERROR)
                }
                done(installed)
            }

            override fun onThrowable(error: Throwable) {
                LOG.warn("$title failed", error)
                notify(project, "Couldn't install ${agent.displayName}", failure(command, error.message.orEmpty()), NotificationType.ERROR)
                done(agent.isInstalled())
            }

            override fun onCancel() = done(agent.isInstalled())
        }
        ProgressManager.getInstance().run(task)
    }

    /** Runs [command] in the system's shell; its exit code and the end of what it printed. */
    private fun run(command: String, indicator: ProgressIndicator): Pair<Int, String> {
        val commandLine = (
            if (SystemInfo.isWindows) GeneralCommandLine("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", command)
            else GeneralCommandLine("/bin/bash", "-c", command)
            )
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withRedirectErrorStream(true)
            .withWorkDirectory(System.getProperty("user.home"))
        // An IDE started from the Dock may not have npm's folder on its PATH.
        npm()?.let { npm ->
            val dir = File(npm).parent
            val path = commandLine.environment["PATH"] ?: System.getenv("PATH").orEmpty()
            if (dir !in path.split(File.pathSeparator)) commandLine.environment["PATH"] = dir + File.pathSeparator + path
        }
        val process = commandLine.createProcess()
        process.outputStream.close()
        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader(StandardCharsets.UTF_8).forEachLine { line ->
                synchronized(output) { output.appendLine(line) }
                indicator.text2 = line.take(120)
            }
        }.apply { isDaemon = true; start() }
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(TIMEOUT_MINUTES)
        while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
            if (indicator.isCanceled || System.currentTimeMillis() > deadline) {
                process.destroy()
                indicator.checkCanceled()
                return -1 to "Stopped after $TIMEOUT_MINUTES minutes."
            }
        }
        reader.join(2_000)
        return process.exitValue() to synchronized(output) { output.toString() }
    }

    /** npm, where Node.js puts it: on the PATH, or Homebrew's or the installer's folder. */
    fun npm(): String? = Executables.findInPath(if (SystemInfo.isWindows) "npm.cmd" else "npm")
        ?: listOf("/opt/homebrew/bin/npm", "/usr/local/bin/npm").firstOrNull { File(it).canExecute() }

    private fun failure(command: String, output: String): String {
        val tail = output.lines().filter { it.isNotBlank() }.takeLast(8).joinToString("<br>") { it.take(200).escapeHtml() }
        return "${if (tail.isEmpty()) "" else "$tail<br><br>"}To install it in a terminal: <code>${command.escapeHtml()}</code>"
    }

    private fun String.escapeHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun notify(project: Project?, title: String, content: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater({
            NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATIONS).createNotification(title, content, type).notify(project)
        }, ModalityState.any())
    }
}
