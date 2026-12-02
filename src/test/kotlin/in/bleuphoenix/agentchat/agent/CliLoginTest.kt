package `in`.bleuphoenix.agentchat.agent

import `in`.bleuphoenix.agentchat.agent.acp.AntigravityProfile
import `in`.bleuphoenix.agentchat.agent.acp.CursorProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CliLoginTest {

    // What `claude auth login` 2.1.311 prints without a terminal, with the address as an OSC 8 hyperlink.
    private val url = "https://claude.com/cai/oauth/authorize?code=true&client_id=x&state=y"
    private val printed = "Opening browser to sign in…\nIf the browser didn't open, visit: \u001B]8;;$url\u0007$url\u001B]8;;\u0007\nPaste code here if prompted > "

    @Test
    fun `the sign-in address is read from the CLI's output once it's complete`() {
        assertEquals(url, CliLogin.signInUrl(printed))
        assertNull("still arriving", CliLogin.signInUrl(printed.substring(0, printed.indexOf(url) + 20)))
        assertNull(CliLogin.signInUrl("Opening browser to sign in…\n"))
    }

    @Test
    fun `terminal escapes are dropped from the output`() {
        assertEquals(
            "Opening browser to sign in…\nIf the browser didn't open, visit: $url\nPaste code here if prompted > ",
            CliLogin.plain(printed),
        )
    }

    @Test
    fun `Antigravity's sign-in output names the account`() {
        val output = "Open this link in a browser to log in with Google:\n\n  https://accounts.google.com/o/oauth2/auth?x=1\n\n" +
            "Then paste the authorization code, or the full URL of the page you land on, and press Enter:\nLogged in as someone@example.com."
        assertEquals("someone@example.com", AntigravityProfile.accountIn(output))
        assertNull(AntigravityProfile.accountIn("login cancelled: no authorization code was entered"))
    }

    @Test
    fun `Cursor's status names the account`() {
        assertEquals("someone@example.com", CursorProfile.accountIn("✓ Logged in as someone@example.com\nTeam: A team (id 1)\n"))
        assertNull(CursorProfile.accountIn("Not logged in\n"))
    }
}
