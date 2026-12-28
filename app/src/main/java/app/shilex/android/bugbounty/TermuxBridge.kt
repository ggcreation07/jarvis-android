package app.shilex.android.bugbounty

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import app.shilex.android.data.KeyVault
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

enum class TermuxTransport { SSH, RUN_COMMAND }

/** Metadata for one supported safe Termux reconnaissance/analysis CLI tool. */
data class TermuxToolSpec(
    val binary: String,
    val purpose: String,
    val installHint: String,
    val installed: Boolean = false,
    val path: String = "",
)

data class TermuxEnvironmentStatus(
    val termuxInstalled: Boolean,
    val runCommandServiceAvailable: Boolean,
    val runCommandPermissionGranted: Boolean,
    val externalAppsNote: String,
    val tools: List<TermuxToolSpec>,
    val discoveryOutput: String = "",
    val connectionState: TermuxConnectionState = TermuxConnectionState.NotChecked,
    val autoRunEnabled: Boolean = false,
    val transportMode: TermuxTransport = TermuxTransport.SSH,
    val sshConfig: TermuxSshConfig = TermuxSshConfig(),
)

sealed class TermuxDispatchResult {
    data class Sent(val command: String, val message: String, val requestId: Int = 0) : TermuxDispatchResult()
    data class Blocked(val code: String, val reason: String) : TermuxDispatchResult()
    data class Unavailable(val reason: String, val setupSteps: String) : TermuxDispatchResult()
}

/**
 * Integrates with the official Termux RUN_COMMAND API (`com.termux.RUN_COMMAND`).
 * - Fixes Android 12+ service launch (`startService` with `startForegroundService` fallback).
 * - Resolves both `/usr/bin` and `~/go/bin` tool paths dynamically.
 * - Reads real `stdout`, `stderr`, `exitCode`, `err`, and `errmsg` callbacks back into JARVIS.
 * - Supports opt-in Auto-Run safe recon + output-driven chaining strictly inside [ScopeProtectionEngine].
 * - Never fabricates command output or executes destructive/out-of-scope commands.
 */
object TermuxBridge {
    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val TERMUX_BIN_DIR = "/data/data/com.termux/files/usr/bin"
    const val TERMUX_HOME_DIR = "/data/data/com.termux/files/home"
    const val SETUP_COMMAND =
        "mkdir -p ~/.termux && (grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null && sed -i 's/^allow-external-apps.*/allow-external-apps = true/' ~/.termux/termux.properties || echo 'allow-external-apps = true' >> ~/.termux/termux.properties) && termux-reload-settings"
    const val SSH_SETUP_COMMAND =
        "pkg update -y && pkg install openssh -y && (grep -qE '^#?[[:space:]]*PasswordAuthentication' \$PREFIX/etc/ssh/sshd_config 2>/dev/null && sed -i 's/^#\\?[[:space:]]*PasswordAuthentication.*/PasswordAuthentication yes/' \$PREFIX/etc/ssh/sshd_config || echo 'PasswordAuthentication yes' >> \$PREFIX/etc/ssh/sshd_config) && echo \"Set your Termux SSH password now:\" && passwd && (pkill sshd 2>/dev/null || true) && sshd && echo \"SSH READY -> Host: 127.0.0.1 | Port: 8022 | User: \$(whoami)\""

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    private const val PREFS_NAME = "jarvis_termux_prefs"
    private const val KEY_AUTO_RUN = "auto_run_safe_recon"
    private const val KEY_TRANSPORT = "termux_transport_mode"
    private const val KEY_SSH_HOST = "termux_ssh_host"
    private const val KEY_SSH_PORT = "termux_ssh_port"
    private const val KEY_SSH_USER = "termux_ssh_user"
    private const val MAX_LOG_ITEMS = 30

    val SUPPORTED_TOOLS: List<TermuxToolSpec> = listOf(
        TermuxToolSpec("dig", "DNS records (A/AAAA/MX/TXT/CNAME)", "pkg install dnsutils"),
        TermuxToolSpec("nslookup", "DNS resolution check", "pkg install dnsutils"),
        TermuxToolSpec("host", "DNS host lookup", "pkg install dnsutils"),
        TermuxToolSpec("whois", "Domain registration & ASN info", "pkg install whois"),
        TermuxToolSpec("curl", "Read-only HTTP headers & response check", "pkg install curl"),
        TermuxToolSpec("openssl", "TLS/SSL protocol & certificate inspection", "pkg install openssl-tool"),
        TermuxToolSpec("jq", "JSON response analysis", "pkg install jq"),
        TermuxToolSpec("nmap", "Permitted passive/service discovery (-sV -T2)", "pkg install nmap"),
        TermuxToolSpec("subfinder", "Passive subdomain discovery", "pkg install golang && go install github.com/projectdiscovery/subfinder/v2/cmd/subfinder@latest"),
        TermuxToolSpec("httpx", "HTTP tech fingerprinting & header probe", "pkg install golang && go install github.com/projectdiscovery/httpx/cmd/httpx@latest"),
    )

    private val requestSeq = AtomicInteger(1000)
    private val pendingReplies = ConcurrentHashMap<Int, CompletableDeferred<TermuxExecutionResult>>()
    private val discoveredPaths = ConcurrentHashMap<String, String>()
    private val stopChainFlag = AtomicBoolean(false)

    @Volatile private var lastDiscoveryText: String = ""
    @Volatile private var discoveredBinaries: Set<String> = emptySet()

    private val _connectionState = MutableStateFlow<TermuxConnectionState>(TermuxConnectionState.NotChecked)
    val connectionState: StateFlow<TermuxConnectionState> = _connectionState.asStateFlow()

    private val _executionLog = MutableStateFlow<List<TermuxExecutionResult>>(emptyList())
    val executionLog: StateFlow<List<TermuxExecutionResult>> = _executionLog.asStateFlow()

    private val _autoRunEnabled = MutableStateFlow(false)
    val autoRunEnabled: StateFlow<Boolean> = _autoRunEnabled.asStateFlow()

    private val _chainRunning = MutableStateFlow(false)
    val chainRunning: StateFlow<Boolean> = _chainRunning.asStateFlow()

    private val _chainStatus = MutableStateFlow("")
    val chainStatus: StateFlow<String> = _chainStatus.asStateFlow()

    private val _transportMode = MutableStateFlow(TermuxTransport.SSH)
    val transportMode: StateFlow<TermuxTransport> = _transportMode.asStateFlow()

    private val _sshConfig = MutableStateFlow(TermuxSshConfig())
    val sshConfig: StateFlow<TermuxSshConfig> = _sshConfig.asStateFlow()

    fun loadPreferences(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _autoRunEnabled.value = prefs.getBoolean(KEY_AUTO_RUN, false)
        val savedMode = prefs.getString(KEY_TRANSPORT, null)
        _transportMode.value = TermuxTransport.entries.firstOrNull { it.name == savedMode } ?: TermuxTransport.SSH
        val hasPwd = KeyVault(context.applicationContext).read(KeyVault.TERMUX_SSH_PASSWORD)?.isNotEmpty() == true
        _sshConfig.value = TermuxSshConfig(
            host = prefs.getString(KEY_SSH_HOST, TermuxSshConfig.DEFAULT_HOST).orEmpty().ifBlank { TermuxSshConfig.DEFAULT_HOST },
            port = prefs.getInt(KEY_SSH_PORT, TermuxSshConfig.DEFAULT_PORT).takeIf { it in 1..65535 } ?: TermuxSshConfig.DEFAULT_PORT,
            username = prefs.getString(KEY_SSH_USER, "").orEmpty(),
            hasPassword = hasPwd,
        )
    }

    fun setTransportMode(context: Context, mode: TermuxTransport) {
        _transportMode.value = mode
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TRANSPORT, mode.name).apply()
        _connectionState.value = TermuxConnectionState.NotChecked
    }

    fun saveSshConfig(
        context: Context,
        host: String,
        port: Int,
        username: String,
        password: String?,
    ): String? {
        val appCtx = context.applicationContext
        val vault = KeyVault(appCtx)
        val existingPwd = vault.read(KeyVault.TERMUX_SSH_PASSWORD).orEmpty()
        val effectivePwd = if (!password.isNullOrEmpty()) password else existingPwd
        val cleanHost = host.trim().ifEmpty { TermuxSshConfig.DEFAULT_HOST }
        val cleanUser = username.trim()
        val validationError = TermuxSshClient.validateConfig(cleanHost, port, cleanUser, effectivePwd)
        if (validationError != null) return validationError

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SSH_HOST, cleanHost)
            .putInt(KEY_SSH_PORT, port)
            .putString(KEY_SSH_USER, cleanUser)
            .putString(KEY_TRANSPORT, TermuxTransport.SSH.name)
            .apply()
        if (!password.isNullOrEmpty()) {
            vault.write(KeyVault.TERMUX_SSH_PASSWORD, password)
        }
        _transportMode.value = TermuxTransport.SSH
        _sshConfig.value = TermuxSshConfig(cleanHost, port, cleanUser, hasPassword = true)
        return null
    }

    suspend fun clearSshCredentials(context: Context) {
        TermuxSshClient.disconnect()
        val appCtx = context.applicationContext
        KeyVault(appCtx).remove(KeyVault.TERMUX_SSH_PASSWORD)
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_SSH_USER)
            .apply()
        _sshConfig.value = _sshConfig.value.copy(username = "", hasPassword = false)
        _connectionState.value = TermuxConnectionState.NotChecked
    }

    suspend fun disconnectSsh() {
        TermuxSshClient.disconnect()
        if (_transportMode.value == TermuxTransport.SSH) {
            _connectionState.value = TermuxConnectionState.NotChecked
        }
    }

    suspend fun resetSshHostKey(context: Context): Boolean = TermuxSshClient.resetHostKey(context)

    fun setAutoRunEnabled(context: Context, enabled: Boolean) {
        _autoRunEnabled.value = enabled
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_RUN, enabled).apply()
    }

    fun stopActiveChain() {
        stopChainFlag.set(true)
        _chainStatus.value = "Stopping recon chain after current step..."
    }

    fun clearExecutionLog() {
        _executionLog.value = emptyList()
    }

    fun installedToolSet(): Set<String> = discoveredBinaries

    fun isTermuxInstalled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        }
        true
    }.getOrDefault(false)

    /** Verifies Termux exposes RunCommandService (distinguishes F-Droid/GitHub Termux from stubs). */
    fun isRunCommandServiceAvailable(context: Context): Boolean = runCatching {
        val intent = Intent(RUN_COMMAND_ACTION).setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveService(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveService(intent, 0)
        }
        resolved != null
    }.getOrDefault(false)

    fun hasRunCommandPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, RUN_COMMAND_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun openTermuxApp(context: Context): Boolean = runCatching {
        val launch = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return false
        context.startActivity(launch)
        true
    }.getOrDefault(false)

    /** Parses `JARVIS_OK:<tool>:<path>` or plain `command -v` output into exact installed tool paths. */
    fun parseDiscoveryOutput(output: String): Map<String, String> {
        val found = linkedMapOf<String, String>()
        val supportedNames = SUPPORTED_TOOLS.map { it.binary }.toSet()
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("JARVIS_OK:")) {
                val parts = line.split(":", limit = 3)
                val bin = parts.getOrNull(1)?.trim().orEmpty()
                val path = parts.getOrNull(2)?.trim().orEmpty()
                if (bin in supportedNames && path.isNotEmpty()) {
                    found[bin] = path
                }
            }
        }
        if (found.isEmpty()) {
            val pathLines = output.lineSequence().map { it.trim() }.filter { it.startsWith("/") }.toList()
            SUPPORTED_TOOLS.forEach { spec ->
                val match = pathLines.firstOrNull { line ->
                    line == "$TERMUX_BIN_DIR/${spec.binary}" ||
                        line.endsWith("/${spec.binary}") && !line.contains(' ')
                }
                if (match != null) {
                    found[spec.binary] = match
                }
            }
        }
        return found
    }

    fun updateDiscoveredToolsFromOutput(output: String) {
        lastDiscoveryText = SecretRedactor.redact(output.trim()).take(4000)
        val parsed = parseDiscoveryOutput(output)
        discoveredPaths.clear()
        discoveredPaths.putAll(parsed)
        discoveredBinaries = parsed.keys.toSet()
    }

    /** Called by [TermuxResultReceiver] when Termux sends back real command output or plugin errors. */
    internal fun onCommandResult(requestId: Int, label: String, result: TermuxExecutionResult) {
        val safeResult = result.copy(
            stdout = SecretRedactor.redact(result.stdout).take(6000),
            stderr = SecretRedactor.redact(result.stderr).take(2000),
            pluginErrMessage = SecretRedactor.redact(result.pluginErrMessage).take(600),
        )
        if (safeResult.isPluginFailure) {
            val hint = when {
                safeResult.pluginErrMessage.contains("allow-external-apps", ignoreCase = true) ->
                    "Open Termux and run the Setup Command below (allow-external-apps = true), then tap Test & Discover."
                safeResult.stderr.isNotBlank() -> safeResult.stderr
                else -> "Check Termux RUN_COMMAND permission and that the tool is installed."
            }
            _connectionState.value = TermuxConnectionState.Error(
                reason = safeResult.pluginErrMessage.ifBlank { "Termux plugin error ${safeResult.pluginErrCode}" },
                setupHint = hint,
            )
        } else if (label == "tool-discovery") {
            updateDiscoveredToolsFromOutput(safeResult.stdout)
            _connectionState.value = TermuxConnectionState.Connected(
                detectedCount = discoveredBinaries.size,
                verifiedAtMs = System.currentTimeMillis(),
            )
        } else {
            _connectionState.value = TermuxConnectionState.Connected(
                detectedCount = discoveredBinaries.size,
                verifiedAtMs = System.currentTimeMillis(),
            )
        }

        if (label != "tool-discovery") {
            _executionLog.value = (listOf(safeResult) + _executionLog.value).take(MAX_LOG_ITEMS)
        }
        pendingReplies.remove(requestId)?.complete(safeResult)
    }

    fun environmentStatus(context: Context): TermuxEnvironmentStatus {
        val installed = isTermuxInstalled(context)
        val serviceOk = installed && isRunCommandServiceAvailable(context)
        val permOk = hasRunCommandPermission(context)
        val mode = _transportMode.value
        val effectiveConn = if (mode == TermuxTransport.SSH) {
            _connectionState.value
        } else {
            when {
                !installed -> TermuxConnectionState.TermuxNotInstalled
                !serviceOk -> TermuxConnectionState.ServiceUnavailable
                !permOk -> TermuxConnectionState.PermissionRequired
                else -> _connectionState.value
            }
        }
        return TermuxEnvironmentStatus(
            termuxInstalled = installed,
            runCommandServiceAvailable = serviceOk,
            runCommandPermissionGranted = permOk,
            externalAppsNote = "In Termux run: echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings",
            tools = SUPPORTED_TOOLS.map {
                val resolved = discoveredPaths[it.binary].orEmpty()
                it.copy(installed = it.binary in discoveredBinaries, path = resolved)
            },
            discoveryOutput = lastDiscoveryText,
            connectionState = effectiveConn,
            autoRunEnabled = _autoRunEnabled.value,
            transportMode = mode,
            sshConfig = _sshConfig.value,
        )
    }

    /** Builds a safe, read-only, rate-limited recon command template for a validated host/domain. */
    fun buildSafeTemplate(kind: String, target: String, rateLimitPerMinute: Int = 20): String? {
        val clean = target.trim()
        val host = ScopeProtectionEngine.normalizeTarget(clean)?.host ?: return null
        val rps = (rateLimitPerMinute / 60).coerceIn(1, 5)
        return when (kind.lowercase()) {
            "dns" -> "dig +noall +answer A AAAA MX TXT CNAME $host"
            "whois" -> "whois $host"
            "headers" -> "curl -sS -I --max-time 10 --max-redirs 0 https://$host"
            "tls" -> "openssl s_client -connect $host:443 -servername $host -brief"
            "subdomains" -> "subfinder -d $host -silent -rl $rps"
            "tech" -> "httpx -u https://$host -status-code -title -tech-detect -no-fallback -rl $rps"
            "ports" -> "nmap -sV -Pn --top-ports 100 -T2 $host"
            else -> null
        }
    }

    /** Generates a read-only probe that detects Termux tools in both `/usr/bin` and `~/go/bin`. */
    fun buildToolDiscoveryCommand(): String =
        "export PATH=\"$TERMUX_BIN_DIR:\$HOME/go/bin:\$PATH\"; echo JARVIS_PONG; for t in dig nslookup host whois curl openssl jq nmap subfinder httpx; do p=\$(command -v \"\$t\" 2>/dev/null || true); [ -n \"\$p\" ] && echo \"JARVIS_OK:\$t:\$p\"; done; true"

    /** Dispatches a scope-validated command to Termux. Honors [userConfirmed] or opt-in [autoRunEnabled]. */
    fun dispatchAuthorizedCommand(
        context: Context,
        rawCommand: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
        userConfirmed: Boolean,
        runInBackground: Boolean = true,
    ): TermuxDispatchResult {
        val verdict = ScopeProtectionEngine.validateCommand(rawCommand, program)
        when (verdict) {
            is ScopeVerdict.Blocked -> return TermuxDispatchResult.Blocked(verdict.code, verdict.reason)
            is ScopeVerdict.NeedsConfirmation -> if (!userConfirmed && !_autoRunEnabled.value) {
                return TermuxDispatchResult.Blocked("confirmation_required", verdict.reason)
            }
            is ScopeVerdict.Allowed -> Unit
        }
        val activeProgram = program
        if (activeProgram != null) {
            rateLimiter.checkAndAcquire(activeProgram)?.let { rateBlock ->
                if (rateBlock is ScopeVerdict.Blocked) {
                    return TermuxDispatchResult.Blocked(rateBlock.code, rateBlock.reason)
                }
            }
        }
        return sendRawIntent(context, rawCommand, runInBackground)
    }

    /** Dispatches a safe in-scope command in background and suspends until Termux returns real output. */
    suspend fun executeAndReadOutput(
        context: Context,
        rawCommand: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
        userConfirmed: Boolean,
        timeoutMs: Long = 25_000L,
    ): Pair<TermuxDispatchResult, TermuxExecutionResult?> {
        if (_transportMode.value == TermuxTransport.SSH) {
            return executeViaSsh(context, rawCommand, program, rateLimiter, userConfirmed, timeoutMs)
        }
        val reqId = requestSeq.incrementAndGet()
        val deferred = CompletableDeferred<TermuxExecutionResult>()
        pendingReplies[reqId] = deferred

        val dispatch = dispatchAuthorizedCommandWithId(
            context = context,
            rawCommand = rawCommand,
            program = program,
            rateLimiter = rateLimiter,
            userConfirmed = userConfirmed,
            runInBackground = true,
            requestId = reqId,
        )
        if (dispatch !is TermuxDispatchResult.Sent) {
            pendingReplies.remove(reqId)
            return dispatch to null
        }

        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (reply == null) {
            pendingReplies.remove(reqId)
            val timeoutResult = TermuxExecutionResult(
                requestId = reqId,
                command = rawCommand,
                stdout = "",
                stderr = "",
                exitCode = -1,
                timedOut = true,
            )
            _connectionState.value = TermuxConnectionState.Error(
                reason = "No reply from Termux within ${timeoutMs / 1000}s.",
                setupHint = "Try switching to SSH mode (127.0.0.1:8022), or check 'allow-external-apps = true' in ~/.termux/termux.properties.",
            )
            _executionLog.value = (listOf(timeoutResult) + _executionLog.value).take(MAX_LOG_ITEMS)
            return dispatch to timeoutResult
        }
        if (!reply.isPluginFailure && !reply.timedOut && program != null) {
            val store = BugBountyStore.get(context)
            store.recordTermuxOutput(program.id, rawCommand, reply)
            val combined = buildString {
                if (reply.stdout.isNotBlank()) appendLine(reply.stdout.trim())
                if (reply.stderr.isNotBlank()) appendLine("[stderr] ${reply.stderr.trim()}")
            }.trim()
            if (combined.isNotEmpty()) {
                store.addEvidence(
                    programId = program.id,
                    kind = "Termux (${rawCommand.take(40)})",
                    target = rawCommand,
                    summary = "Exit code ${reply.exitCode} from authorized Termux command.",
                    rawSnippet = SecretRedactor.redact(combined),
                )
            }
        }
        return dispatch to reply
    }

    private suspend fun executeViaSsh(
        context: Context,
        rawCommand: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
        userConfirmed: Boolean,
        timeoutMs: Long,
    ): Pair<TermuxDispatchResult, TermuxExecutionResult?> {
        val verdict = ScopeProtectionEngine.validateCommand(rawCommand, program)
        when (verdict) {
            is ScopeVerdict.Blocked -> return TermuxDispatchResult.Blocked(verdict.code, verdict.reason) to null
            is ScopeVerdict.NeedsConfirmation -> if (!userConfirmed && !_autoRunEnabled.value) {
                return TermuxDispatchResult.Blocked("confirmation_required", verdict.reason) to null
            }
            is ScopeVerdict.Allowed -> Unit
        }
        if (program != null) {
            rateLimiter.checkAndAcquire(program)?.let { rateBlock ->
                if (rateBlock is ScopeVerdict.Blocked) {
                    return TermuxDispatchResult.Blocked(rateBlock.code, rateBlock.reason) to null
                }
            }
        }
        val tokens = ScopeProtectionEngine.tokenize(rawCommand.trim())
        if (tokens.isEmpty()) return TermuxDispatchResult.Blocked("empty_command", "Command is empty.") to null
        val binary = tokens.first()
        if (!Regex("^[a-zA-Z0-9._-]+$").matches(binary)) {
            return TermuxDispatchResult.Blocked("invalid_binary", "Invalid tool binary name.") to null
        }
        val args = tokens.drop(1)
        if (args.any { arg -> arg.any { it.isISOControl() } }) {
            return TermuxDispatchResult.Blocked("invalid_arguments", "Command arguments contain control characters.") to null
        }

        loadPreferences(context)
        val cfg = _sshConfig.value
        val pwd = KeyVault(context.applicationContext).read(KeyVault.TERMUX_SSH_PASSWORD).orEmpty()
        TermuxSshClient.validateConfig(cfg.host, cfg.port, cfg.username, pwd)?.let { msg ->
            val hint = "Open Termux, run: pkg install openssh -y && passwd && sshd, then enter Host (127.0.0.1), Port (8022), Username (whoami), and Password."
            _connectionState.value = TermuxConnectionState.Error(msg, hint)
            return TermuxDispatchResult.Unavailable(msg, hint) to null
        }

        val resolvedPath = discoveredPaths[binary]
            ?.takeIf { it.startsWith(TERMUX_BIN_DIR) || it.startsWith("$TERMUX_HOME_DIR/") }
        val shellCommand = TermuxSshClient.buildShellCommand(tokens, resolvedPath)
        val reqId = requestSeq.incrementAndGet()
        val reply = TermuxSshClient.execute(
            context = context,
            config = cfg,
            password = pwd,
            command = shellCommand,
            requestId = reqId,
            displayCommand = rawCommand,
            timeoutMs = timeoutMs,
        )
        onCommandResult(reqId, rawCommand, reply)

        if (reply.timedOut) {
            _connectionState.value = TermuxConnectionState.Error(
                reason = "SSH command timed out after ${timeoutMs / 1000}s.",
                setupHint = "Check that Termux sshd is active and the target responds.",
            )
        } else if (!reply.isPluginFailure && program != null) {
            val store = BugBountyStore.get(context)
            store.recordTermuxOutput(program.id, rawCommand, reply)
            val combined = buildString {
                if (reply.stdout.isNotBlank()) appendLine(reply.stdout.trim())
                if (reply.stderr.isNotBlank()) appendLine("[stderr] ${reply.stderr.trim()}")
            }.trim()
            if (combined.isNotEmpty()) {
                store.addEvidence(
                    programId = program.id,
                    kind = "Termux SSH (${rawCommand.take(40)})",
                    target = rawCommand,
                    summary = "Exit code ${reply.exitCode} from authorized Termux SSH command.",
                    rawSnippet = SecretRedactor.redact(combined),
                )
            }
        }
        return TermuxDispatchResult.Sent(
            command = rawCommand,
            message = "Executed via Termux SSH (${cfg.username}@${cfg.host}:${cfg.port}).",
            requestId = reqId,
        ) to reply
    }

    /** Dispatches the read-only tool-discovery probe and awaits the real round-trip reply (SSH or RUN_COMMAND). */
    suspend fun testConnectionAndDiscoverTools(context: Context, timeoutMs: Long = 12_000L): TermuxDispatchResult {
        _connectionState.value = TermuxConnectionState.Checking
        if (_transportMode.value == TermuxTransport.SSH) {
            loadPreferences(context)
            val cfg = _sshConfig.value
            val pwd = KeyVault(context.applicationContext).read(KeyVault.TERMUX_SSH_PASSWORD).orEmpty()
            TermuxSshClient.validateConfig(cfg.host, cfg.port, cfg.username, pwd)?.let { msg ->
                val hint = "In Termux run: pkg update && pkg install openssh -y, passwd, sshd, whoami — then enter Host, Port 8022, Username & Password."
                _connectionState.value = TermuxConnectionState.Error(msg, hint)
                return TermuxDispatchResult.Unavailable(msg, hint)
            }
            val reqId = requestSeq.incrementAndGet()
            val reply = TermuxSshClient.execute(
                context = context,
                config = cfg,
                password = pwd,
                command = buildToolDiscoveryCommand(),
                requestId = reqId,
                displayCommand = "tool-discovery",
                timeoutMs = timeoutMs,
            )
            onCommandResult(reqId, "tool-discovery", reply)
            if (reply.isPluginFailure) {
                return TermuxDispatchResult.Unavailable(
                    reason = reply.pluginErrMessage.ifBlank { "SSH connection failed." },
                    setupSteps = reply.stderr.ifBlank { "Verify sshd is running in Termux on ${cfg.host}:${cfg.port}." },
                )
            }
            if (reply.timedOut) {
                val hint = "Ensure sshd is running in Termux and reachable at ${cfg.host}:${cfg.port}."
                _connectionState.value = TermuxConnectionState.Error("SSH discovery timed out.", hint)
                return TermuxDispatchResult.Unavailable("SSH discovery timed out.", hint)
            }
            return TermuxDispatchResult.Sent(
                command = "tool-discovery",
                message = "SSH Connected (${cfg.username}@${cfg.host}:${cfg.port})! Detected ${discoveredBinaries.size} tool(s): ${discoveredBinaries.joinToString(", ").ifEmpty { "none yet — check install hints" }}.",
                requestId = reqId,
            )
        }

        val reqId = requestSeq.incrementAndGet()
        val deferred = CompletableDeferred<TermuxExecutionResult>()
        pendingReplies[reqId] = deferred

        val dispatch = sendToTermux(
            context = context,
            executablePath = "$TERMUX_BIN_DIR/sh",
            args = arrayOf("-c", buildToolDiscoveryCommand()),
            displayCommand = "tool-discovery",
            runInBackground = true,
            requestId = reqId,
        )
        if (dispatch !is TermuxDispatchResult.Sent) {
            pendingReplies.remove(reqId)
            if (dispatch is TermuxDispatchResult.Unavailable) {
                _connectionState.value = TermuxConnectionState.Error(dispatch.reason, dispatch.setupSteps)
            }
            return dispatch
        }

        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (reply == null) {
            pendingReplies.remove(reqId)
            _connectionState.value = TermuxConnectionState.Error(
                reason = "Termux did not reply. Usually 'allow-external-apps = true' is not enabled in Termux.",
                setupHint = "Switch to SSH mode (recommended) or tap 'Copy Setup Cmd', run it in Termux, then tap 'Test & Discover' again.",
            )
            return TermuxDispatchResult.Unavailable(
                reason = "Termux did not reply within ${timeoutMs / 1000}s.",
                setupSteps = "Switch to SSH mode or enable allow-external-apps = true in Termux.",
            )
        }
        if (reply.isPluginFailure) {
            return TermuxDispatchResult.Unavailable(
                reason = reply.pluginErrMessage.ifBlank { "Termux rejected the command (code ${reply.pluginErrCode})." },
                setupSteps = "Open Termux, run the Setup Command (allow-external-apps = true), and grant RUN_COMMAND permission.",
            )
        }
        return TermuxDispatchResult.Sent(
            command = "tool-discovery",
            message = "Connected to Termux! Detected ${discoveredBinaries.size} tool(s): ${discoveredBinaries.joinToString(", ").ifEmpty { "none yet — check install hints" }}.",
            requestId = reqId,
        )
    }

    /** Non-suspending fire-and-forget discovery kept for quick UI actions. */
    fun dispatchToolDiscovery(context: Context): TermuxDispatchResult {
        _connectionState.value = TermuxConnectionState.Checking
        return sendToTermux(
            context = context,
            executablePath = "$TERMUX_BIN_DIR/sh",
            args = arrayOf("-c", buildToolDiscoveryCommand()),
            displayCommand = "tool-discovery",
            runInBackground = true,
            requestId = requestSeq.incrementAndGet(),
        )
    }

    /**
     * Runs an output-driven, strictly scope-protected multi-step safe recon chain in Termux.
     * After each step returns real stdout/stderr, [TermuxReconPlanner] chooses the next safe step.
     */
    suspend fun runAutonomousReconChain(
        context: Context,
        target: String,
        program: BugBountyProgram?,
        store: BugBountyStore,
        allowPortScan: Boolean = false,
        maxSteps: Int = 5,
    ): List<Pair<NextReconStep, TermuxExecutionResult>> {
        loadPreferences(context)
        if (!_autoRunEnabled.value) {
            _chainStatus.value = "Enable 'Auto-Run Safe Recon' toggle first so JARVIS can chain safe commands."
            return emptyList()
        }
        val scopeCheck = ScopeProtectionEngine.validateTarget(target, program)
        if (scopeCheck is ScopeVerdict.Blocked) {
            _chainStatus.value = "BLOCKED: ${scopeCheck.reason}"
            return emptyList()
        }
        val activeProgram = program ?: return emptyList()
        val cappedSteps = maxSteps.coerceIn(1, 6)
        stopChainFlag.set(false)
        _chainRunning.value = true
        val history = mutableListOf<Pair<NextReconStep, TermuxExecutionResult>>()
        try {
            var next = TermuxReconPlanner.initialStep(target, activeProgram, discoveredBinaries)
            while (next != null && history.size < cappedSteps && !stopChainFlag.get()) {
                _chainStatus.value = "Step ${history.size + 1}/$cappedSteps: ${next.kind} → ${next.target} (${next.rationale})"
                val minDelay = activeProgram.policy.minDelayMs.coerceIn(250L, 10_000L)
                if (history.isNotEmpty()) delay(minDelay)

                val (dispatch, result) = executeAndReadOutput(
                    context = context,
                    rawCommand = next.command,
                    program = activeProgram,
                    rateLimiter = store.rateLimiter,
                    userConfirmed = false,
                    timeoutMs = 30_000L,
                )
                if (dispatch !is TermuxDispatchResult.Sent) {
                    _chainStatus.value = when (dispatch) {
                        is TermuxDispatchResult.Blocked -> "Chain stopped (${dispatch.reason})"
                        is TermuxDispatchResult.Unavailable -> "Chain stopped (${dispatch.reason})"
                        else -> "Chain stopped."
                    }
                    break
                }
                if (result != null) {
                    history += next to result
                    if (result.isPluginFailure || result.timedOut) {
                        _chainStatus.value = "Chain stopped: ${result.compactSummary(220)}"
                        break
                    }
                    if (result.exitCode == 127) {
                        _chainStatus.value = "Step ${history.size}: '${next.kind}' tool is missing in Termux — install it or tap Connect SSH & Discover."
                    }
                }
                next = TermuxReconPlanner.chooseNextStep(
                    baseTarget = target,
                    program = activeProgram,
                    completedSteps = history,
                    installedTools = discoveredBinaries,
                    allowPortScan = allowPortScan,
                    maxSteps = cappedSteps,
                )
            }
            if (stopChainFlag.get()) {
                _chainStatus.value = "Recon chain stopped by user after ${history.size} step(s)."
            } else if (_chainStatus.value.startsWith("Step ")) {
                _chainStatus.value = "Auto-chain finished (${history.size} step(s)). Real outputs saved to Evidence."
            }
        } finally {
            _chainRunning.value = false
        }
        return history
    }

    private fun dispatchAuthorizedCommandWithId(
        context: Context,
        rawCommand: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
        userConfirmed: Boolean,
        runInBackground: Boolean,
        requestId: Int,
    ): TermuxDispatchResult {
        val verdict = ScopeProtectionEngine.validateCommand(rawCommand, program)
        when (verdict) {
            is ScopeVerdict.Blocked -> return TermuxDispatchResult.Blocked(verdict.code, verdict.reason)
            is ScopeVerdict.NeedsConfirmation -> if (!userConfirmed && !_autoRunEnabled.value) {
                return TermuxDispatchResult.Blocked("confirmation_required", verdict.reason)
            }
            is ScopeVerdict.Allowed -> Unit
        }
        if (program != null) {
            rateLimiter.checkAndAcquire(program)?.let { rateBlock ->
                if (rateBlock is ScopeVerdict.Blocked) {
                    return TermuxDispatchResult.Blocked(rateBlock.code, rateBlock.reason)
                }
            }
        }
        return sendRawIntent(context, rawCommand, runInBackground, requestId)
    }

    private fun sendRawIntent(
        context: Context,
        rawCommand: String,
        runInBackground: Boolean,
        requestId: Int = requestSeq.incrementAndGet(),
    ): TermuxDispatchResult {
        val tokens = ScopeProtectionEngine.tokenize(rawCommand.trim())
        if (tokens.isEmpty()) return TermuxDispatchResult.Blocked("empty_command", "Command is empty.")
        val binary = tokens.first()
        if (!Regex("^[a-zA-Z0-9._-]+$").matches(binary)) {
            return TermuxDispatchResult.Blocked("invalid_binary", "Invalid tool binary name.")
        }
        val args = tokens.drop(1)
        if (args.any { arg -> arg.any { it.isISOControl() } }) {
            return TermuxDispatchResult.Blocked("invalid_arguments", "Command arguments contain control characters.")
        }
        val resolvedPath = discoveredPaths[binary]
            ?.takeIf { it.startsWith(TERMUX_BIN_DIR) || it.startsWith("$TERMUX_HOME_DIR/") }
        return if (resolvedPath != null) {
            sendToTermux(
                context = context,
                executablePath = resolvedPath,
                args = args.toTypedArray(),
                displayCommand = rawCommand,
                runInBackground = runInBackground,
                requestId = requestId,
            )
        } else {
            // Invoke via Termux `env` with ~/go/bin included (no shell interpretation) so pkg & go tools both resolve.
            val envArgs = arrayOf("PATH=$TERMUX_BIN_DIR:$TERMUX_HOME_DIR/go/bin", "--", binary, *args.toTypedArray())
            sendToTermux(
                context = context,
                executablePath = "$TERMUX_BIN_DIR/env",
                args = envArgs,
                displayCommand = rawCommand,
                runInBackground = runInBackground,
                requestId = requestId,
            )
        }
    }

    private fun sendToTermux(
        context: Context,
        executablePath: String,
        args: Array<String>,
        displayCommand: String,
        runInBackground: Boolean,
        requestId: Int,
    ): TermuxDispatchResult {
        if (!isTermuxInstalled(context)) {
            return TermuxDispatchResult.Unavailable(
                reason = "Termux is not installed on this device.",
                setupSteps = "Install Termux from F-Droid or GitHub Releases (not the outdated Play Store stub), then enable allow-external-apps = true.",
            )
        }
        if (!isRunCommandServiceAvailable(context)) {
            return TermuxDispatchResult.Unavailable(
                reason = "Installed Termux does not expose RunCommandService.",
                setupSteps = "Install the latest Termux APK from F-Droid or GitHub Releases.",
            )
        }
        if (!hasRunCommandPermission(context)) {
            return TermuxDispatchResult.Unavailable(
                reason = "Termux RUN_COMMAND permission is not granted.",
                setupSteps = "Tap 'Grant Permission' above (or allow Termux RUN_COMMAND in Android Settings → Apps → JARVIS → Permissions).",
            )
        }
        return runCatching {
            val callbackIntent = Intent(context, TermuxResultReceiver::class.java).apply {
                setPackage(context.packageName)
                putExtra(TermuxResultReceiver.EXTRA_COMMAND_LABEL, displayCommand)
                putExtra(TermuxResultReceiver.EXTRA_REQUEST_ID, requestId)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, requestId, callbackIntent, pendingFlags)

            val intent = Intent(RUN_COMMAND_ACTION).apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                putExtra(EXTRA_COMMAND_PATH, executablePath)
                putExtra(EXTRA_ARGUMENTS, args)
                putExtra(EXTRA_WORKDIR, TERMUX_HOME_DIR)
                putExtra(EXTRA_BACKGROUND, runInBackground)
                putExtra(EXTRA_SESSION_ACTION, "0")
                putExtra(EXTRA_PENDING_INTENT, pending)
            }
            // Prefer startService() when in foreground to avoid Android 12+ foreground-service start timeouts.
            try {
                context.startService(intent)
            } catch (bgErr: IllegalStateException) {
                Diag.w("termux: startService failed (${bgErr.message}), retrying startForegroundService")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    throw bgErr
                }
            }
            TermuxDispatchResult.Sent(
                command = displayCommand,
                message = if (runInBackground) {
                    "Dispatched to Termux in background — waiting for real stdout/stderr reply..."
                } else {
                    "Opened and sent safe command in Termux."
                },
                requestId = requestId,
            )
        }.getOrElse { err ->
            Diag.w("termux: dispatch failed (${err.javaClass.simpleName}: ${err.message})")
            TermuxDispatchResult.Unavailable(
                reason = "Could not dispatch to Termux (${err.javaClass.simpleName}: ${err.message}).",
                setupSteps = "Tap 'Grant Permission', then run the Setup Command inside Termux (allow-external-apps = true).",
            )
        }
    }
}
