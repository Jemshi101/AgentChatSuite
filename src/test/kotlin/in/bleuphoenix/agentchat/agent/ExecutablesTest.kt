package `in`.bleuphoenix.agentchat.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExecutablesTest {

    @get:Rule
    val dirs = TemporaryFolder()

    @Test
    fun `on Windows a command is found with its extension`() {
        val bin = dirs.newFolder("bin")
        File(bin, "agent.cmd").writeText("@echo off")
        assertEquals(File(bin, "agent.cmd").path, Executables.findInPath("agent", bin.path, onWindows = true))
        assertNull("elsewhere only an executable file of that name counts", Executables.findInPath("agent", bin.path, onWindows = false))
    }

    @Test
    fun `elsewhere the executable is found by its name`() {
        val bin = dirs.newFolder("bin")
        File(bin, "agy").apply { writeText("#!/bin/sh"); setExecutable(true) }
        assertEquals(File(bin, "agy").path, Executables.findInPath("agy", "/nonexistent${File.pathSeparator}${bin.path}", onWindows = false))
    }
}
