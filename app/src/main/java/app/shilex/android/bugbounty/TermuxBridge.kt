package app.shilex.android.bugbounty

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Metadata for one supported safe Termux reconnaissance/analysis CLI tool. */
data class TermuxToolSpec(
    val binary: String,
    val purpose: String,
    val installHint: String,
    val installed: Boolean = false,
)

data class TermuxEnvironmentStatus(
    val termuxInstalled: Boolean,
    val runCommandPermissionGranted: Boolean,
    val externalAppsNote: String,
    val tools: List<TermuxToolSpec>,
    val discoveryOutput: String = "",
)

sealed class TermuxDispatchResult {
    data class Sent(val command: String, val message: String) : TermuxDispatchResult()
    data class Blocked(val code: String, val reason: String) : TermuxDispatchResult()
    data class Unavailable(val reason: String, val setupSteps: String) : TermuxDispatchResult()
}

/**
 * Integrates with the official Termux RUN_COMMAND API (`com.termux.RUN_COMMAND`).
 * - Strictly validates every command via [ScopeProtectionEngine] and [RateLimitTracker].
 * - Never executes destructive, brute-force, exploit, or out-of-scope commands.
 * - Reports honest Termux / permission / tool status — never fabricates command output.
 */
object TermuxBridge {
    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val TERMUX_BIN_DIR = "/data/data/com.termux/files/usr/bin"
    private const val TERMUX_HOME_DIR = "/data/data/com.termux/files/home"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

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

    @Volatile private var lastDiscoveryText: String = ""
    @Volatile private var discoveredBinaries: Set<String> = emptySet()

    fun isTermuxInstalled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        }
        true
    }.getOrDefault(false)

    fun hasRunCommandPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, RUN_COMMAND_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun updateDiscoveredToolsFromOutput(output: String) {
        lastDiscoveryText = SecretRedactor.redact(output.trim()).take(4000)
        val found = mutableSetOf<String>()
        SUPPORTED_TOOLS.forEach { spec ->
            if (Regex("""(?m)(?:^|[\s/])""" + Regex.escape(spec.binary) + """(?:\s|$)""").containsMatchIn(output)) {
                found += spec.binary
            }
        }
        discoveredBinaries = found
    }

    fun environmentStatus(context: Context): TermuxEnvironmentStatus = TermuxEnvironmentStatus(
        termuxInstalled = isTermuxInstalled(context),
        runCommandPermissionGranted = hasRunCommandPermission(context),
        externalAppsNote = "In Termux run: echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings",
        tools = SUPPORTED_TOOLS.map { it.copy(installed = it.binary in discoveredBinaries) },
        discoveryOutput = lastDiscoveryText,
    )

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

    /** Generates the read-only command to dynamically detect which supported tools are installed in Termux. */
    fun buildToolDiscoveryCommand(): String =
        "for t in dig nslookup host whois curl openssl jq nmap subfinder httpx; do command -v \"\$t\" && echo \"\$t\" || true; done"

    /** Dispatches a scope-validated command to Termux ONLY after explicit user confirmation. */
    fun dispatchAuthorizedCommand(
        context: Context,
        rawCommand: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
        userConfirmed: Boolean,
        runInBackground: Boolean = false,
    ): TermuxDispatchResult {
        val verdict = ScopeProtectionEngine.validateCommand(rawCommand, program)
        when (verdict) {
            is ScopeVerdict.Blocked -> return TermuxDispatchResult.Blocked(verdict.code, verdict.reason)
            is ScopeVerdict.NeedsConfirmation -> if (!userConfirmed) {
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

    /** Dispatches the read-only tool-discovery probe to Termux (no network targets). */
    fun dispatchToolDiscovery(context: Context): TermuxDispatchResult {
        val script = buildToolDiscoveryCommand()
        return sendToTermux(
            context = context,
            executablePath = "$TERMUX_BIN_DIR/sh",
            args = arrayOf("-c", script),
            displayCommand = "tool-discovery",
            runInBackground = true,
        )
    }

    private fun sendRawIntent(
        context: Context,
        rawCommand: String,
        runInBackground: Boolean,
    ): TermuxDispatchResult {
        val tokens = rawCommand.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return TermuxDispatchResult.Blocked("empty_command", "Command is empty.")
        val binary = tokens.first()
        val args = tokens.drop(1).toTypedArray()
        return sendToTermux(
            context = context,
            executablePath = "$TERMUX_BIN_DIR/$binary",
            args = args,
            displayCommand = rawCommand,
            runInBackground = runInBackground,
        )
    }

    private fun sendToTermux(
        context: Context,
        executablePath: String,
        args: Array<String>,
        displayCommand: String,
        runInBackground: Boolean,
    ): TermuxDispatchResult {
        if (!isTermuxInstalled(context)) {
            return TermuxDispatchResult.Unavailable(
                reason = "Termux is not installed on this device.",
                setupSteps = "Install Termux from F-Droid/GitHub Releases, then enable allow-external-apps = true in ~/.termux/termux.properties.",
            )
        }
        if (!hasRunCommandPermission(context)) {
            return TermuxDispatchResult.Unavailable(
                reason = "Termux RUN_COMMAND permission is not granted.",
                setupSteps = "Open Android Settings -> Apps -> JARVIS -> Permissions -> Allow Termux commands, and set allow-external-apps = true in ~/.termux/termux.properties.",
            )
        }
        return runCatching {
            val callbackIntent = Intent(context, TermuxResultReceiver::class.java).apply {
                putExtra(TermuxResultReceiver.EXTRA_COMMAND_LABEL, displayCommand)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, displayCommand.hashCode(), callbackIntent, pendingFlags)

            val intent = Intent(RUN_COMMAND_ACTION).apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                putExtra(EXTRA_COMMAND_PATH, executablePath)
                putExtra(EXTRA_ARGUMENTS, args)
                putExtra(EXTRA_WORKDIR, TERMUX_HOME_DIR)
                putExtra(EXTRA_BACKGROUND, runInBackground)
                putExtra(EXTRA_SESSION_ACTION, "0")
                putExtra(EXTRA_PENDING_INTENT, pending)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            TermuxDispatchResult.Sent(
                command = displayCommand,
                message = "Sent safe command to Termux. Review output directly inside Termux or in the Evidence tab once Termux replies.",
            )
        }.getOrElse { err ->
            TermuxDispatchResult.Unavailable(
                reason = "Could not dispatch to Termux (${err.javaClass.simpleName}: ${err.message}).",
                setupSteps = "Make sure Termux has allow-external-apps = true in ~/.termux/termux.properties and run termux-reload-settings.",
            )
        }
    }
}
