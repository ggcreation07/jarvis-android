package app.shilex.android.bugbounty

import android.content.Context
import app.shilex.android.Diag
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class TermuxSshConfig(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val username: String = "",
    val hasPassword: Boolean = false,
) {
    val isReadyForConnect: Boolean
        get() = host.isNotBlank() && port in 1..65535 && username.isNotBlank() && hasPassword

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 8022
    }
}

/**
 * Direct SSH client for Termux `sshd` (typically 127.0.0.1:8022, or LAN/custom host:port)
 * using modern `com.github.mwiede:jsch` (supports ssh-ed25519, rsa-sha2-256/512, password &
 * keyboard-interactive authentication, and TOFU host-key pinning inside app-private storage).
 */
object TermuxSshClient {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val MAX_OUTPUT_BYTES = 128 * 1024

    private val sessionMutex = Mutex()
    @Volatile private var cachedSession: Session? = null
    @Volatile private var cachedEndpoint: String = ""

    fun validateConfig(host: String, port: Int, username: String, password: String): String? {
        val h = host.trim()
        val u = username.trim()
        return when {
            h.isEmpty() || h.any { it.isWhitespace() || it.isISOControl() } ->
                "Enter a valid SSH host (e.g. 127.0.0.1)."
            port !in 1..65535 ->
                "Enter a valid SSH port between 1 and 65535 (Termux default is 8022)."
            u.isEmpty() || u.any { it.isWhitespace() || it.isISOControl() } ->
                "Enter your Termux username (run 'whoami' in Termux, e.g. u0_a312)."
            password.isEmpty() ->
                "Enter your Termux SSH password (set it in Termux using 'passwd')."
            else -> null
        }
    }

    /** Escapes a single argument safely for POSIX `/bin/sh` (`'...'`). */
    fun shellQuote(arg: String): String = "'${arg.replace("'", "'\"'\"'")}'"

    /**
     * Builds a shell-safe execution string for a validated recon command token list without
     * exposing user arguments to shell interpolation.
     */
    fun buildShellCommand(tokens: List<String>, resolvedPath: String?): String {
        val binary = tokens.first()
        val args = tokens.drop(1)
        val pathPrefix = "PATH=\"${TermuxBridge.TERMUX_BIN_DIR}:\$HOME/go/bin:\$PATH\""
        return if (!resolvedPath.isNullOrBlank()) {
            val escapedBin = shellQuote(resolvedPath)
            val escapedArgs = args.joinToString(" ") { shellQuote(it) }
            if (escapedArgs.isEmpty()) "$pathPrefix $escapedBin" else "$pathPrefix $escapedBin $escapedArgs"
        } else {
            val escapedAll = (listOf(binary) + args).joinToString(" ") { shellQuote(it) }
            "$pathPrefix env -- $escapedAll"
        }
    }

    fun knownHostsFile(context: Context): File =
        File(context.applicationContext.filesDir, "bugbounty/ssh_known_hosts")

    suspend fun disconnect() {
        sessionMutex.withLock {
            runCatching { cachedSession?.disconnect() }
            cachedSession = null
            cachedEndpoint = ""
        }
    }

    suspend fun resetHostKey(context: Context): Boolean {
        disconnect()
        return withContext(Dispatchers.IO) {
            val f = knownHostsFile(context)
            !f.exists() || f.delete()
        }
    }

    suspend fun execute(
        context: Context,
        config: TermuxSshConfig,
        password: String,
        command: String,
        requestId: Int,
        displayCommand: String,
        timeoutMs: Long = 20_000L,
    ): TermuxExecutionResult {
        validateConfig(config.host, config.port, config.username, password)?.let { msg ->
            return TermuxExecutionResult(
                requestId = requestId,
                command = displayCommand,
                stdout = "",
                stderr = "",
                exitCode = -1,
                pluginErrCode = 1,
                pluginErrMessage = msg,
            )
        }

        val host = config.host.trim()
        val port = config.port
        val username = config.username.trim()

        return withContext(Dispatchers.IO) {
            var attempt = 0
            var lastErr: Throwable? = null
            while (attempt < 2) {
                attempt++
                try {
                    val session = obtainSession(context, host, port, username, password)
                    return@withContext runExecChannel(session, command, requestId, displayCommand, timeoutMs)
                } catch (err: Throwable) {
                    lastErr = err
                    val msg = err.message.orEmpty()
                    val isAuthOrKeyError = msg.contains("Auth fail", ignoreCase = true) ||
                        msg.contains("HostKey", ignoreCase = true) ||
                        msg.contains("REMOTE HOST IDENTIFICATION", ignoreCase = true)
                    disconnectQuietly()
                    if (isAuthOrKeyError || attempt >= 2) break
                    delay(180)
                }
            }
            val (reason, hint) = friendlyError(lastErr ?: IllegalStateException("Unknown SSH error"), host, port, username)
            Diag.w("termux-ssh: failed ($reason)")
            TermuxExecutionResult(
                requestId = requestId,
                command = displayCommand,
                stdout = "",
                stderr = hint,
                exitCode = -1,
                pluginErrCode = 2,
                pluginErrMessage = reason,
            )
        }
    }

    private suspend fun obtainSession(
        context: Context,
        host: String,
        port: Int,
        username: String,
        password: String,
    ): Session = sessionMutex.withLock {
        val key = "$username@$host:$port#${password.hashCode()}"
        val current = cachedSession
        if (current != null && current.isConnected && cachedEndpoint == key) {
            return@withLock current
        }
        runCatching { current?.disconnect() }
        cachedSession = null
        cachedEndpoint = ""

        val khFile = knownHostsFile(context)
        khFile.parentFile?.mkdirs()
        if (!khFile.exists()) khFile.createNewFile()

        val jsch = JSch()
        jsch.setKnownHosts(khFile.absolutePath)

        val session = jsch.getSession(username, host, port)
        session.setPassword(password)
        session.setConfig("StrictHostKeyChecking", "ask")
        session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        session.setConfig("MaxAuthTries", "2")
        session.userInfo = object : UserInfo, UIKeyboardInteractive {
            override fun getPassphrase(): String? = null
            override fun getPassword(): String = password
            override fun promptPassword(message: String?): Boolean = true
            override fun promptPassphrase(message: String?): Boolean = false
            override fun promptYesNo(message: String?): Boolean {
                // TOFU: trust the first-seen host key when the user connects, pinning it to known_hosts.
                return message?.contains("authenticity of host", ignoreCase = true) == true
            }
            override fun showMessage(message: String?) {}
            override fun promptKeyboardInteractive(
                destination: String?,
                name: String?,
                instruction: String?,
                prompt: Array<out String>?,
                echo: BooleanArray?,
            ): Array<String> = Array(prompt?.size ?: 1) { password }
        }
        session.connect(CONNECT_TIMEOUT_MS)
        cachedSession = session
        cachedEndpoint = key
        Diag.i("termux-ssh: connected to $username@$host:$port")
        session
    }

    private suspend fun disconnectQuietly() {
        sessionMutex.withLock {
            runCatching { cachedSession?.disconnect() }
            cachedSession = null
            cachedEndpoint = ""
        }
    }

    private suspend fun runExecChannel(
        session: Session,
        command: String,
        requestId: Int,
        displayCommand: String,
        timeoutMs: Long,
    ): TermuxExecutionResult = coroutineScope {
        val channel = session.openChannel("exec") as ChannelExec
        try {
            channel.setCommand(command)
            channel.inputStream = null
            val outStream = channel.inputStream
            val errStream = channel.errStream
            channel.connect(CONNECT_TIMEOUT_MS)

            val outDeferred = async(Dispatchers.IO) { readBounded(outStream) }
            val errDeferred = async(Dispatchers.IO) { readBounded(errStream) }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                delay(40)
            }
            val timedOut = !channel.isClosed
            if (timedOut) {
                runCatching { channel.disconnect() }
                return@coroutineScope TermuxExecutionResult(
                    requestId = requestId,
                    command = displayCommand,
                    stdout = runCatching { outDeferred.await() }.getOrDefault(""),
                    stderr = runCatching { errDeferred.await() }.getOrDefault(""),
                    exitCode = -1,
                    timedOut = true,
                )
            }
            val stdout = outDeferred.await()
            val stderr = errDeferred.await()
            TermuxExecutionResult(
                requestId = requestId,
                command = displayCommand,
                stdout = stdout,
                stderr = stderr,
                exitCode = channel.exitStatus,
            )
        } finally {
            runCatching { channel.disconnect() }
        }
    }

    private fun readBounded(stream: InputStream): String {
        val buffer = ByteArray(4096)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < MAX_OUTPUT_BYTES) {
            val read = runCatching { stream.read(buffer) }.getOrDefault(-1)
            if (read <= 0) break
            val keep = minOf(read, MAX_OUTPUT_BYTES - total)
            out.write(buffer, 0, keep)
            total += keep
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun friendlyError(err: Throwable, host: String, port: Int, username: String): Pair<String, String> {
        val root = generateSequence(err) { it.cause }.lastOrNull() ?: err
        val msg = listOfNotNull(err.message, root.message).joinToString(" ")
        return when {
            root is ConnectException || msg.contains("ECONNREFUSED", ignoreCase = true) ||
                msg.contains("Connection refused", ignoreCase = true) ->
                "Connection refused on $host:$port (Termux sshd is not listening)." to
                    "Open Termux, run 'sshd', and check with 'ss -tlnp | grep $port'."
            root is SocketTimeoutException || msg.contains("timed out", ignoreCase = true) ->
                "SSH timed out reaching $host:$port." to
                    "Check host/port ($host:$port) and confirm 'sshd' is running in Termux."
            root is UnknownHostException || root is NoRouteToHostException ->
                "Host '$host' is unreachable." to
                    "Use 127.0.0.1 for Termux on this phone, or check your Wi-Fi/Tailscale IP."
            msg.contains("HostKey has been changed", ignoreCase = true) ||
                msg.contains("REMOTE HOST IDENTIFICATION HAS CHANGED", ignoreCase = true) ->
                "SSH host key changed for $host:$port." to
                    "If you reinstalled Termux or regenerated OpenSSH keys, tap 'Reset Host Key' and reconnect."
            msg.contains("Auth fail", ignoreCase = true) || msg.contains("Auth cancel", ignoreCase = true) ->
                "SSH login failed for '$username'." to
                    "Run 'whoami' in Termux for exact username, set password via 'passwd', and ensure 'PasswordAuthentication yes' is in \$PREFIX/etc/ssh/sshd_config then restart 'pkill sshd; sshd'."
            else ->
                (err.message ?: "SSH error (${err.javaClass.simpleName})") to
                    "Check Termux: pkg install openssh -y, passwd, sshd, whoami, ss -tlnp | grep $port."
        }
    }
}
