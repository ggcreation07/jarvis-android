package app.shilex.android.bugbounty

import java.util.Locale

/** Live round-trip connection state between JARVIS and Termux RUN_COMMAND. */
sealed class TermuxConnectionState {
    data object NotChecked : TermuxConnectionState()
    data object TermuxNotInstalled : TermuxConnectionState()
    data object ServiceUnavailable : TermuxConnectionState()
    data object PermissionRequired : TermuxConnectionState()
    data object Checking : TermuxConnectionState()
    data class Connected(val detectedCount: Int, val verifiedAtMs: Long) : TermuxConnectionState()
    data class Error(val reason: String, val setupHint: String = "") : TermuxConnectionState()
}

/** Real stdout/stderr/exitCode/error captured from a Termux RUN_COMMAND execution. */
data class TermuxExecutionResult(
    val requestId: Int,
    val command: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val pluginErrCode: Int = 0,
    val pluginErrMessage: String = "",
    val timedOut: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val isPluginFailure: Boolean get() = pluginErrCode != 0 || pluginErrMessage.isNotBlank()
    val isSuccess: Boolean get() = !timedOut && !isPluginFailure && exitCode == 0

    fun compactSummary(maxChars: Int = 1200): String = buildString {
        if (timedOut) {
            append("Timed out waiting for Termux reply.")
            return@buildString
        }
        if (isPluginFailure) {
            append("Termux error ($pluginErrCode): ${pluginErrMessage.ifBlank { "Rejected by Termux." }}")
            return@buildString
        }
        append("exit=$exitCode")
        if (stdout.isNotBlank()) {
            append("\nstdout:\n").append(stdout.trim())
        }
        if (stderr.isNotBlank()) {
            append("\nstderr:\n").append(stderr.trim())
        }
    }.take(maxChars)
}

/** Planned next step derived strictly from the real output of previous safe recon commands. */
data class NextReconStep(
    val kind: String,
    val target: String,
    val command: String,
    val rationale: String,
)

/**
 * Pure, deterministic output-driven recon planner.
 * Reads real Termux output from each completed step and proposes the next safe, read-only,
 * in-scope command — stopping immediately on errors, out-of-scope redirects, or missing tools.
 */
object TermuxReconPlanner {
    private val LOCATION_HEADER_REGEX = Regex("""(?im)^location:\s*(https?://\S+)""")
    private val HOSTNAME_LINE_REGEX = Regex("""^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,}$""", RegexOption.IGNORE_CASE)
    private val IPV4_REGEX = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")

    /** Returns the initial safe step for a target based on installed tools. */
    fun initialStep(
        target: String,
        program: BugBountyProgram?,
        installedTools: Set<String>,
    ): NextReconStep? {
        val host = ScopeProtectionEngine.normalizeTarget(target)?.host ?: return null
        val rpm = program?.policy?.rateLimitPerMinute ?: 20
        val kind = when {
            installedTools.isEmpty() || "dig" in installedTools -> "dns"
            "curl" in installedTools -> "headers"
            "whois" in installedTools -> "whois"
            "openssl" in installedTools -> "tls"
            else -> return null
        }
        val cmd = TermuxBridge.buildSafeTemplate(kind, host, rpm) ?: return null
        return NextReconStep(
            kind = kind,
            target = host,
            command = cmd,
            rationale = "Starting safe recon with '$kind' on in-scope target $host.",
        )
    }

    /** Chooses the next safe read-only step from the real output of completed steps. */
    fun chooseNextStep(
        baseTarget: String,
        program: BugBountyProgram?,
        completedSteps: List<Pair<NextReconStep, TermuxExecutionResult>>,
        installedTools: Set<String>,
        allowPortScan: Boolean = false,
        maxSteps: Int = 5,
    ): NextReconStep? {
        if (completedSteps.size >= maxSteps) return null
        if (program == null || program.policy.needsRecheck || program.policy.inScope.isEmpty()) return null
        val host = ScopeProtectionEngine.normalizeTarget(baseTarget)?.host ?: return null
        val rpm = program.policy.rateLimitPerMinute
        val doneKinds = completedSteps.map { it.first.kind }.toSet()

        val lastPair = completedSteps.lastOrNull() ?: return initialStep(baseTarget, program, installedTools)
        val (lastStep, lastResult) = lastPair

        if (lastResult.timedOut || lastResult.isPluginFailure) return null

        // Never follow redirects or chase assets that are outside program scope.
        if (lastStep.kind == "headers" && lastResult.stdout.isNotBlank()) {
            val redirectUrl = LOCATION_HEADER_REGEX.find(lastResult.stdout)?.groupValues?.getOrNull(1)
            if (redirectUrl != null) {
                val verdict = ScopeProtectionEngine.validateDiscoveredAsset(redirectUrl, program, "HTTP redirect")
                if (verdict is ScopeVerdict.Blocked) {
                    // Stop chasing the redirect; continue only with independent checks on the approved host.
                    return pickFallbackFollowUp(host, program, doneKinds, installedTools, allowPortScan, rpm,
                        note = "Stopped following out-of-scope redirect ($redirectUrl); checking approved host $host only.")
                }
            }
        }

        // After DNS: if host resolved to IP/CNAME, inspect HTTP headers next.
        if (lastStep.kind == "dns" && "headers" !in doneKinds && canUse("curl", installedTools)) {
            val resolved = IPV4_REGEX.containsMatchIn(lastResult.stdout) ||
                lastResult.stdout.contains("CNAME", ignoreCase = true) ||
                lastResult.stdout.isNotBlank()
            if (resolved) {
                return buildStep("headers", host, rpm, "DNS resolved for $host — checking read-only HTTP headers & redirect safety.")
            }
        }

        // After headers: inspect TLS certificate/protocol if HTTPS answered or headers returned.
        if (lastStep.kind == "headers" && "tls" !in doneKinds && canUse("openssl", installedTools)) {
            val hasHttpResponse = lastResult.stdout.contains("HTTP/", ignoreCase = true)
            if (hasHttpResponse) {
                return buildStep("tls", host, rpm, "HTTP response received from $host — inspecting TLS certificate & protocol.")
            }
        }

        // After subdomains: only probe the FIRST newly discovered subdomain that passes strict scope validation.
        if (lastStep.kind == "subdomains" && "tech" !in doneKinds && canUse("httpx", installedTools)) {
            val validSub = lastResult.stdout.lineSequence()
                .map { it.trim().lowercase(Locale.ROOT) }
                .firstOrNull { line ->
                    HOSTNAME_LINE_REGEX.matches(line) &&
                        ScopeProtectionEngine.validateDiscoveredAsset(line, program, "subfinder") is ScopeVerdict.Allowed
                }
            if (validSub != null) {
                return buildStep("tech", validSub, rpm, "Discovered in-scope subdomain '$validSub' — fingerprinting HTTP tech safely.")
            }
        }

        return pickFallbackFollowUp(
            host = host,
            program = program,
            doneKinds = doneKinds,
            installedTools = installedTools,
            allowPortScan = allowPortScan,
            rpm = rpm,
            note = "Continuing safe authorized recon on $host.",
        )
    }

    private fun pickFallbackFollowUp(
        host: String,
        program: BugBountyProgram,
        doneKinds: Set<String>,
        installedTools: Set<String>,
        allowPortScan: Boolean,
        rpm: Int,
        note: String,
    ): NextReconStep? {
        val hasWildcard = program.policy.inScope.any { it.type == ScopeAssetType.Wildcard }
        val candidates = buildList {
            if ("whois" !in doneKinds && canUse("whois", installedTools)) add("whois")
            if ("headers" !in doneKinds && canUse("curl", installedTools)) add("headers")
            if ("tls" !in doneKinds && canUse("openssl", installedTools)) add("tls")
            if (hasWildcard && "subdomains" !in doneKinds && "subfinder" in installedTools) add("subdomains")
            if ("tech" !in doneKinds && "httpx" in installedTools) add("tech")
            if (allowPortScan && "ports" !in doneKinds && "nmap" in installedTools) add("ports")
        }
        for (kind in candidates) {
            val step = buildStep(kind, host, rpm, "$note Next: $kind.") ?: continue
            if (ScopeProtectionEngine.validateCommand(step.command, program) !is ScopeVerdict.Blocked) {
                return step
            }
        }
        return null
    }

    private fun buildStep(kind: String, target: String, rpm: Int, rationale: String): NextReconStep? {
        val cmd = TermuxBridge.buildSafeTemplate(kind, target, rpm) ?: return null
        return NextReconStep(kind = kind, target = target, command = cmd, rationale = rationale)
    }

    private fun canUse(tool: String, installedTools: Set<String>): Boolean =
        installedTools.isEmpty() || tool in installedTools
}
