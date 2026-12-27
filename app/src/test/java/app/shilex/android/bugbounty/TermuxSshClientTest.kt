package app.shilex.android.bugbounty

import java.net.ConnectException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxSshClientTest {
    @Test
    fun validateConfigAcceptsValidTermuxCredentialsAndRejectsInvalidOnes() {
        assertNull(TermuxSshClient.validateConfig("127.0.0.1", 8022, "u0_a312", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("", 8022, "u0_a312", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("127.0.0.1", 0, "u0_a312", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("127.0.0.1", 70000, "u0_a312", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("127.0.0.1", 8022, "", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("127.0.0.1", 8022, "u0 a312", "secret123"))
        assertNotNull(TermuxSshClient.validateConfig("127.0.0.1", 8022, "u0_a312", ""))
    }

    @Test
    fun buildShellCommandSafelyQuotesArgumentsAndUsesResolvedBinaryWhenAvailable() {
        val withPath = TermuxSshClient.buildShellCommand(
            listOf("curl", "-sS", "-I", "https://api.acme.example/a'b"),
            "/data/data/com.termux/files/usr/bin/curl",
        )
        assertTrue(withPath.contains("'/data/data/com.termux/files/usr/bin/curl'"))
        assertTrue(withPath.contains("'-sS' '-I' 'https://api.acme.example/a'\"'\"'b'"))

        val fallbackEnv = TermuxSshClient.buildShellCommand(
            listOf("dig", "api.acme.example"),
            null,
        )
        assertTrue(fallbackEnv.contains("env -- 'dig' 'api.acme.example'"))
    }

    @Test
    fun friendlyErrorExplainsSshdPortAuthAndHostKeyFixes() {
        val (refused, refusedHint) = TermuxSshClient.friendlyError(
            ConnectException("Connection refused"),
            "127.0.0.1",
            8022,
            "u0_a312",
        )
        assertTrue(refused.contains("127.0.0.1:8022"))
        assertTrue(refusedHint.contains("sshd"))
        assertTrue(refusedHint.contains("8022"))

        val (timedOut, _) = TermuxSshClient.friendlyError(
            SocketTimeoutException("connect timed out"),
            "127.0.0.1",
            8022,
            "u0_a312",
        )
        assertTrue(timedOut.contains("timed out"))

        val (authErr, authHint) = TermuxSshClient.friendlyError(
            RuntimeException("Auth fail"),
            "127.0.0.1",
            8022,
            "u0_a312",
        )
        assertTrue(authErr.contains("u0_a312"))
        assertTrue(authHint.contains("whoami"))
        assertTrue(authHint.contains("passwd"))

        val (keyErr, keyHint) = TermuxSshClient.friendlyError(
            RuntimeException("HostKey has been changed"),
            "127.0.0.1",
            8022,
            "u0_a312",
        )
        assertTrue(keyErr.contains("host key changed", ignoreCase = true))
        assertTrue(keyHint.contains("Reset Host Key"))
        assertEquals("127.0.0.1", TermuxSshConfig.DEFAULT_HOST)
        assertEquals(8022, TermuxSshConfig.DEFAULT_PORT)
    }
}
