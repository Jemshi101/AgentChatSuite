package `in`.bleuphoenix.agentchat.cli

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** PowerShell reads as Antigravity runs them on Windows: allowed inside the project, anything more asks. */
class PowerShellReadOnlyTest {

    @get:Rule
    val dirs = TemporaryFolder()

    private val project: File by lazy { dirs.newFolder("project").also { File(it, "OrchidKart/lib").mkdirs() } }

    private fun allowed(command: String) = PowerShellReadOnly.isReadOnlyInside(command, project)

    @Test
    fun `reads Antigravity runs are allowed`() {
        listOf(
            "Get-ChildItem -Depth 2 | Select-Object FullName, PSIsContainer",
            "Write-Host \"=== OrchidKart/lib ===\"; Get-ChildItem -Path \"OrchidKart\\lib\" -Recurse -File -Filter \"*.dart\" " +
                "-ErrorAction SilentlyContinue | ForEach-Object { \$_.FullName }; Write-Host \"=== flutter_base/lib ===\"; " +
                "Get-ChildItem -Path \"flutter_base\\lib\" -Recurse -File -Filter \"*.dart\" -ErrorAction SilentlyContinue | " +
                "ForEach-Object { \$_.FullName }; Write-Host \"=== OrchidKart top files ===\"; Get-ChildItem -Path \"OrchidKart\" " +
                "-Depth 1 | Select-Object -ExpandProperty Name",
            "Get-Content OrchidKart/lib/main.dart",
            "gc .\\pubspec.yaml | Select-String -Pattern 'version'",
            "Get-ChildItem -Recurse | Where-Object { \$_.Name -like '*.kt' } | Measure-Object",
            "dir",
            "Get-ChildItem -Path ${project.path}",
            SCRIPT,
        ).forEach { assertTrue(it, allowed(it)) }
    }

    @Test
    fun `a script's variables are only trusted with paths in the project`() {
        assertFalse(allowed("\$root = \"C:\\Windows\"\nGet-ChildItem -Path \$root -Recurse"))
        assertFalse(allowed("Get-ChildItem -Path \$env:USERPROFILE"))
        assertFalse(allowed("Get-ChildItem -Path \$HOME"))
        assertTrue(allowed("\$root = \"OrchidKart\\lib\"\nGet-ChildItem -Path \$root -Recurse"))
    }

    @Test
    fun `moving into the project and read-only programs are allowed`() {
        listOf(
            "Set-Location \"${project.path}\"; git status --short; flutter --version",
            "cd OrchidKart; git log --oneline -5",
            "Set-Location -Path OrchidKart\\lib; Get-ChildItem",
            "git diff --stat; git log --format=%H -3",
            "git --version",
            "flutter analyze",
            "git status --short | Select-String 'lib'",
        ).forEach { assertTrue(it, allowed(it)) }
    }

    @Test
    fun `moving out of the project or running other programs asks`() {
        listOf(
            "Set-Location C:\\Windows; Get-Content hosts",
            "cd ~; Get-Content .ssh/id_rsa",
            "cd; Get-Content .ssh/id_rsa",
            "cd -; Get-ChildItem",
            "Set-Location \$HOME",
            "git commit -m 'x'",
            "git push",
            "git -c core.pager=evil log",
            "flutter pub get",
            "npm install",
            "Get-Content a.py | python3 -",
            "git log --format=\"\$(Remove-Item build)\"",
            "C:\\tools\\git.exe status",
        ).forEach { assertFalse(it, allowed(it)) }
    }

    @Test
    fun `anything that writes, runs or reads elsewhere asks`() {
        listOf(
            "Get-ChildItem > files.txt",
            "Get-ChildItem | Out-File files.txt",
            "Remove-Item -Recurse build",
            "Get-ChildItem | ForEach-Object { Remove-Item \$_ }",
            "Get-ChildItem | ForEach-Object { \$_.Delete() }",
            "Get-Content C:\\Windows\\System32\\drivers\\etc\\hosts",
            "Get-Content ~/.ssh/id_rsa",
            "Get-Content -Path /etc/passwd",
            "Invoke-Expression 'rm -rf build'",
            "& ./script.ps1",
            "Write-Host \$(whoami)",
            "Write-Host \"\$(Remove-Item build)\"",
            "[System.IO.File]::Delete('a.txt')",
            "Get-ChildItem | Select-Object @{n='x';e={ Remove-Item \$_ }}",
            "Start-Process notepad",
            "",
        ).forEach { assertFalse(it, allowed(it)) }
    }

    private companion object {
        /** Antigravity's search for build and get methods on Windows, as it sent it. */
        val SCRIPT = """
            |${'$'}root = "OrchidKart\lib\src\presentation"
            |${'$'}files = Get-ChildItem -Path ${'$'}root -Recurse -File -Filter "*.dart" | Sort-Object FullName
            |
            |Write-Host "=== 1. Existing _build* methods ==="
            |Select-String -Path ${'$'}files.FullName -Pattern "\b_build[A-Za-z0-9_]*\s*\(" | ForEach-Object {
            |    ${'$'}rel = ${'$'}_.Path.Replace((Resolve-Path ${'$'}root).Path + "\", "")
            |    "${'$'}rel`:${'$'}(${'$'}_.LineNumber): ${'$'}(${'$'}_.Line.Trim())"
            |}
            |
            |Write-Host "`n=== 2. Existing _get* methods (declarations) ==="
            |Select-String -Path ${'$'}files.FullName -Pattern "(Widget|PreferredSizeWidget|List<Widget>)\??\s+_get[A-Za-z0-9_]*\s*\(" | ForEach-Object {
            |    ${'$'}rel = ${'$'}_.Path.Replace((Resolve-Path ${'$'}root).Path + "\", "")
            |    "${'$'}rel`:${'$'}(${'$'}_.LineNumber): ${'$'}(${'$'}_.Line.Trim())"
            |}
            |
            |Write-Host "`n=== 4. InkWell usages ==="
            |Select-String -Path ${'$'}files.FullName -Pattern "\bInkWell\b" | ForEach-Object {
            |    ${'$'}rel = ${'$'}_.Path.Replace((Resolve-Path ${'$'}root).Path + "\", "")
            |    "${'$'}rel`:${'$'}(${'$'}_.LineNumber): ${'$'}(${'$'}_.Line.Trim())"
            |}
        """.trimMargin()
    }
}
