package `in`.bleuphoenix.agentchat.cli

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Test and analysis commands, run without asking when Settings allows it; anything more still asks. */
class TestCommandsTest {

    @get:Rule
    val dirs = TemporaryFolder()

    private val project: File by lazy { dirs.newFolder("project").also { File(it, "app").mkdirs() } }

    private fun allowed(command: String) = TestCommands.isTestOrAnalysis(command, project)

    @Test
    fun `tests and analysis are allowed`() {
        listOf(
            "./gradlew test",
            "./gradlew :CsUiKit:testDebugUnitTest --tests '*CsEditSirenViewModelTest*'",
            "./gradlew :app:testHandyappDebugUnitTest --tests \"com.example.LoginTest\" -q --console=plain",
            "./gradlew spotlessCheck lint detekt",
            "./gradlew compileDebugKotlin --offline --stacktrace",
            "./gradlew check -x lint",
            "gradle test",
            "timeout 300 ./gradlew test",
            "cd ${project.path}/app && ./gradlew test",
            "cd app && ../gradlew test",
            "flutter test test/widget_test.dart",
            "flutter analyze",
            "dart analyze lib",
            "npm test",
            "npm run lint",
            "yarn test --watch=false",
            "npx tsc --noEmit",
            "pytest -k login",
            "python3 -m pytest tests",
            "go test ./...",
            "go vet ./...",
            "cargo clippy",
            "mvn -q test",
            "xcodebuild -scheme App -destination 'platform=iOS Simulator,name=iPhone 16' test",
        ).forEach { assertTrue(it, allowed(it)) }
    }

    @Test
    fun `anything more still asks`() {
        listOf(
            "./gradlew publish",
            "./gradlew installDebug",
            "./gradlew test --scan",
            "./gradlew test -Pkey=value",
            "./gradlew test --init-script evil.gradle",
            "./gradlew test; rm -rf build",
            "./gradlew test && rm -rf ~",
            "./gradlew test | tee out.txt",
            "./gradlew test > out.txt",
            "./gradlew test \$(cat tasks)",
            "cd /tmp && ./gradlew test",
            "cd .. && ./gradlew test",
            "flutter test --update-goldens",
            "flutter run",
            "npm install",
            "npm run deploy",
            "npx eslint --fix src",
            "cargo clippy --fix",
            "python3 script.py",
            "go run main.go",
            "pod install",
            "rm -rf build",
            "",
        ).forEach { assertFalse(it, allowed(it)) }
    }
}
