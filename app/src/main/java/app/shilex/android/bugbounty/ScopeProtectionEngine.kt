package app.shilex.android.bugbounty

import java.net.InetAddress
import java.net.URI
import java.util.Locale

/** Decision returned before ANY bug bounty probe, HTTP request, or Termux command runs. */
sealed class ScopeVerdict {
    data class Allowed(val reason: String, val matchedRule: ScopeRule? = null) : ScopeVerdict()
    data class NeedsConfirmation(val reason: String, val target: String, val commandPreview: String = "") : ScopeVerdict()
    data class Blocked(val code: String, val reason: String) : ScopeVerdict()
}

/** Masks cookies, tokens, auth headers, and passwords before saving evidence or sending to AI. */
object SecretRedactor {
    private val HEADER_SECRET_REGEX = Regex(
        """(?im)^(\s*(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-auth-token|x-csrf-token|x-xsrf-token)\s*:\s*)(.+)$""",
    )
    private val INLINE_SECRET_REGEX = Regex(
        """(?i)(bearer\s+[A-Za-z0-9\-._~+/]+=*|((?:password|passwd|session_?id|csrf_?token|access_?token|refresh_?token|id_?token|api_?key)\s*[:=]\s*["']?)[^\s"'&,;]+)""",
    )

    fun redact(text: String): String {
        if (text.isBlank()) return text
        val step1 = HEADER_SECRET_REGEX.replace(text) { m -> "${m.groupValues[1]}[REDACTED]" }
        return INLINE_SECRET_REGEX.replace(step1) { m ->
            val prefix = m.groupValues[2]
            if (prefix.isNotEmpty()) "${prefix}[REDACTED]" else "Bearer [REDACTED]"
        }
    }
}

/** Enforces per-program request rate limits and minimum spacing between requests. */
class RateLimitTracker(private val clockMs: () -> Long = System::currentTimeMillis) {
    private val timestampsByProgram = mutableMapOf<String, ArrayDeque<Long>>()

    @Synchronized
    fun checkAndAcquire(program: BugBountyProgram): ScopeVerdict? {
        val maxPerMin = program.policy.rateLimitPerMinute.coerceIn(1, 120)
        val minDelay = program.policy.minDelayMs.coerceIn(0L, 60_000L)
        val now = clockMs()
        val window = timestampsByProgram.getOrPut(program.id) { ArrayDeque() }
        val cutoff = now - 60_000L
        while (window.isNotEmpty() && window.first() <= cutoff) {
            window.removeFirst()
        }
        val last = window.lastOrNull()
        if (last != null && minDelay > 0L && (now - last) < minDelay) {
            val waitMs = minDelay - (now - last)
            return ScopeVerdict.Blocked(
                code = "rate_limit_delay",
                reason = "Rate limit delay active for ${program.name}. Wait ${waitMs}ms before the next request.",
            )
        }
        if (window.size >= maxPerMin) {
            return ScopeVerdict.Blocked(
                code = "rate_limit_exceeded",
                reason = "Rate limit reached for ${program.name} ($maxPerMin req/min). Wait before sending more requests.",
            )
        }
        window.addLast(now)
        return null
    }

    @Synchronized
    fun reset(programId: String? = null) {
        if (programId == null) timestampsByProgram.clear() else timestampsByProgram.remove(programId)
    }
}

/**
 * Strict, fail-closed Scope Protection Engine.
 * - Out-of-scope rules ALWAYS override in-scope rules.
 * - Wildcard rules (*.example.com) never match apex (example.com) or suffix spoofs (evil-example.com).
 * - Unclear scope, missing program, or stale/updated policy pending re-check blocks all testing.
 * - Redirect targets and discovered subdomains are never automatically treated as in-scope.
 */
object ScopeProtectionEngine {
    val ALLOWED_TERMUX_TOOLS = setOf(
        "dig", "nslookup", "host", "whois", "curl", "openssl", "jq",
        "subfinder", "amass", "httpx", "whatweb", "nmap", "echo", "command", "which",
    )

    private val BLOCKED_TOOLS = setOf(
        "rm", "rmdir", "dd", "mkfs", "chmod", "chown", "sudo", "su", "kill", "pkill",
        "sqlmap", "hydra", "medusa", "metasploit", "msfconsole", "msfvenom", "john", "hashcat",
        "aircrack-ng", "ettercap", "responder", "nikto", "wfuzz", "ffuf", "gobuster", "dirsearch",
        "dalfox", "nuclei", "xsstrike", "commix", "nc", "netcat", "ncat", "socat",
        "python", "python3", "perl", "ruby", "bash", "sh", "zsh", "eval", "exec", "wget",
    )

    private val SHELL_CHAIN_REGEX = Regex("""[;&|`]|(\$\()|(\|\s*(?:sh|bash|zsh|python))|>>|(?<!-)>(?!>)""")
    private val DESTRUCTIVE_HTTP_REGEX = Regex("""(?i)(?:^|\s)(?:-X|--request)\s*(?:DELETE|PUT|PATCH|TRACE|CONNECT)\b|(?:^|\s)(?:-d|--data|--data-raw|--data-binary|--upload-file|-T|-F)(?:\s|=|$)""")
    private val UNSAFE_NMAP_REGEX = Regex("""(?i)(?:^|\s)(?:-sU|-sS|-A|-O|-T\s*[45])(?:\s|$)|--script\s*=?\s*(?:vuln|exploit|brute|dos|intrusive|auth)""")
    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    private val DOMAIN_TOKEN_REGEX = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$""")
    private val SENSITIVE_CONFIRM_TOOLS = setOf("nmap", "subfinder", "amass", "httpx", "whatweb")

    fun validateTarget(rawTarget: String, program: BugBountyProgram?): ScopeVerdict {
        if (program == null) {
            return ScopeVerdict.Blocked("no_program", "No bug bounty program is selected. Select or import a program first.")
        }
        val policy = program.policy
        if (policy.needsRecheck) {
            return ScopeVerdict.Blocked(
                "policy_recheck_required",
                "Policy for ${program.name} was updated. Review and confirm the updated scope before continuing.",
            )
        }
        if (policy.inScope.isEmpty()) {
            return ScopeVerdict.Blocked(
                "unclear_scope",
                "In-scope assets for ${program.name} are empty or unclear. Testing is blocked until scope is confirmed.",
            )
        }
        val target = rawTarget.trim()
        if (target.isEmpty() || target.any { it.isISOControl() || it.isWhitespace() }) {
            return ScopeVerdict.Blocked("invalid_target", "Target is empty or contains invalid characters.")
        }

        val normalized = normalizeTarget(target)
            ?: return ScopeVerdict.Blocked("invalid_target", "Could not safely parse target: $target")

        // Out-of-scope always wins over in-scope.
        for (rule in policy.outOfScope) {
            if (matchesRule(normalized, rule)) {
                return ScopeVerdict.Blocked(
                    "out_of_scope",
                    "BLOCKED: '${normalized.display}' matches out-of-scope rule '${rule.pattern}'.",
                )
            }
        }

        for (rule in policy.inScope) {
            if (matchesRule(normalized, rule)) {
                return ScopeVerdict.Allowed(
                    reason = "In-scope under '${rule.pattern}' (${rule.type.label}).",
                    matchedRule = rule,
                )
            }
        }

        return ScopeVerdict.Blocked(
            "not_in_scope",
            "BLOCKED: '${normalized.display}' is not listed in ${program.name}'s approved in-scope assets.",
        )
    }

    /** Validates HTTP redirects or discovered subdomains without assuming they inherit parent authorization. */
    fun validateDiscoveredAsset(rawAsset: String, program: BugBountyProgram?, source: String): ScopeVerdict {
        val verdict = validateTarget(rawAsset, program)
        return when (verdict) {
            is ScopeVerdict.Allowed -> verdict
            is ScopeVerdict.Blocked -> ScopeVerdict.Blocked(
                verdict.code,
                "${verdict.reason} ($source targets are never automatically treated as in-scope.)",
            )
            is ScopeVerdict.NeedsConfirmation -> verdict
        }
    }

    /** Validates a Termux command string before execution or previewing. */
    fun validateCommand(rawCommand: String, program: BugBountyProgram?): ScopeVerdict {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) {
            return ScopeVerdict.Blocked("empty_command", "Command is empty.")
        }
        if (SHELL_CHAIN_REGEX.containsMatchIn(cmd)) {
            return ScopeVerdict.Blocked(
                "shell_chaining_blocked",
                "Shell chaining, command substitution, piping to interpreters, and file redirection are blocked.",
            )
        }
        val tokens = tokenize(cmd)
        if (tokens.isEmpty()) {
            return ScopeVerdict.Blocked("empty_command", "Command could not be parsed.")
        }
        val tool = tokens.first().lowercase(Locale.ROOT)
        if (tool in BLOCKED_TOOLS) {
            return ScopeVerdict.Blocked(
                "blocked_tool",
                "Tool '$tool' is blocked because destructive, brute-force, exploit, or arbitrary shell commands are not permitted.",
            )
        }
        if (tool !in ALLOWED_TERMUX_TOOLS) {
            return ScopeVerdict.Blocked(
                "tool_not_allowlisted",
                "Tool '$tool' is not in the safe read-only recon allowlist.",
            )
        }
        if (tool == "curl" && DESTRUCTIVE_HTTP_REGEX.containsMatchIn(cmd)) {
            return ScopeVerdict.Blocked(
                "destructive_http_blocked",
                "Mutating HTTP methods (DELETE/PUT/PATCH) and data-upload flags are blocked.",
            )
        }
        if (tool == "nmap" && UNSAFE_NMAP_REGEX.containsMatchIn(cmd)) {
            return ScopeVerdict.Blocked(
                "unsafe_nmap_flags",
                "Aggressive, UDP, OS-fingerprint, or exploit/brute/vuln nmap scripts are blocked.",
            )
        }
        // Safe tool-discovery commands take no network target.
        if (tool == "command" || tool == "which" || tool == "echo") {
            return ScopeVerdict.Allowed("Local tool discovery / read-only command.")
        }

        val targets = extractTargetsFromTokens(tokens, tool)
        if (targets.isEmpty()) {
            return ScopeVerdict.Blocked("no_target_found", "Could not identify a target host/URL to verify against scope.")
        }
        for (target in targets) {
            val verdict = validateTarget(target, program)
            if (verdict is ScopeVerdict.Blocked) return verdict
        }

        val primaryTarget = targets.first()
        return if (tool in SENSITIVE_CONFIRM_TOOLS) {
            ScopeVerdict.NeedsConfirmation(
                reason = "'$tool' performs active/broad enumeration against $primaryTarget. Confirm you want to run this within program rate limits.",
                target = primaryTarget,
                commandPreview = cmd,
            )
        } else {
            ScopeVerdict.NeedsConfirmation(
                reason = "Confirm before dispatching '$tool' to Termux for in-scope target $primaryTarget.",
                target = primaryTarget,
                commandPreview = cmd,
            )
        }
    }

    internal data class NormalizedTarget(
        val raw: String,
        val scheme: String?,
        val host: String,
        val path: String,
        val display: String,
        val isIp: Boolean,
        val isAppId: Boolean,
    )

    internal fun normalizeTarget(raw: String): NormalizedTarget? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.contains("://")) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
            if (host.isEmpty()) return null
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val isIp = isIpv4(host) || host.contains(':')
            return NormalizedTarget(trimmed, scheme, host, path, "$scheme://$host$path", isIp, false)
        }
        // Strip optional host:port for bare endpoints (not IPv6).
        val noPath = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
        val path = if ('/' in trimmed) "/${trimmed.substringAfter('/').substringBefore('?').substringBefore('#')}" else "/"
        val hostCandidate = if (noPath.count { it == ':' } == 1) noPath.substringBefore(':') else noPath
        val host = hostCandidate.lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty()) return null
        val isIp = isIpv4(host) || (':' in host && host.all { it.isLetterOrDigit() || it == ':' || it == '.' })
        val isAppId = !isIp && (host.startsWith("com.") || host.startsWith("org.") || host.startsWith("app."))
        val validDomain = isIp || DOMAIN_TOKEN_REGEX.matches(host)
        if (!validDomain) return null
        return NormalizedTarget(trimmed, null, host, path, host, isIp, isAppId && path == "/")
    }

    internal fun matchesRule(target: NormalizedTarget, rule: ScopeRule): Boolean {
        val pattern = rule.pattern.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (pattern.isEmpty()) return false
        return when (rule.type) {
            ScopeAssetType.Wildcard -> matchesWildcardHost(target.host, pattern)
            ScopeAssetType.Domain -> !target.isIp && target.host == stripSchemeAndPath(pattern)
            ScopeAssetType.App -> target.host == pattern
            ScopeAssetType.Ip -> target.isIp && target.host == pattern
            ScopeAssetType.Cidr -> target.isIp && matchesIpv4Cidr(target.host, pattern)
            ScopeAssetType.UrlPrefix, ScopeAssetType.ApiEndpoint -> matchesUrlPrefix(target, pattern)
        }
    }

    /** `*.example.com` matches `api.example.com` and `a.b.example.com`, NOT `example.com` or `evil-example.com`. */
    internal fun matchesWildcardHost(host: String, pattern: String): Boolean {
        val clean = stripSchemeAndPath(pattern)
        if (!clean.startsWith("*.")) return host == clean
        val suffix = clean.removePrefix("*.")
        if (suffix.isEmpty() || !suffix.contains('.')) return false
        return host.endsWith(".$suffix") && host.length > suffix.length + 1
    }

    private fun matchesUrlPrefix(target: NormalizedTarget, pattern: String): Boolean {
        if (pattern.contains("://")) {
            val ruleUri = runCatching { URI(pattern) }.getOrNull() ?: return false
            val rScheme = ruleUri.scheme?.lowercase(Locale.ROOT) ?: return false
            val rHost = ruleUri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
            val rPath = ruleUri.rawPath.orEmpty().ifEmpty { "/" }.trimEnd('/')
            if (target.scheme != null && target.scheme != rScheme) return false
            val hostOk = if (rHost.startsWith("*.")) matchesWildcardHost(target.host, rHost) else target.host == rHost
            if (!hostOk) return false
            if (rPath.isEmpty()) return true
            val tPath = target.path
            return tPath == rPath || tPath.startsWith("$rPath/")
        }
        val cleanHost = pattern.substringBefore('/').trimEnd('.')
        val rPath = if ('/' in pattern) "/${pattern.substringAfter('/')}".trimEnd('/') else ""
        val hostOk = if (cleanHost.startsWith("*.")) matchesWildcardHost(target.host, cleanHost) else target.host == cleanHost
        if (!hostOk) return false
        if (rPath.isEmpty()) return true
        return target.path == rPath || target.path.startsWith("$rPath/")
    }

    internal fun matchesIpv4Cidr(ip: String, cidr: String): Boolean {
        val slash = cidr.indexOf('/')
        if (slash <= 0) return ip == cidr
        val netIp = cidr.substring(0, slash)
        val prefixLen = cidr.substring(slash + 1).toIntOrNull() ?: return false
        if (prefixLen !in 0..32) return false
        val ipInt = ipv4ToInt(ip) ?: return false
        val netInt = ipv4ToInt(netIp) ?: return false
        val mask = if (prefixLen == 0) 0 else (-1 shl (32 - prefixLen))
        return (ipInt and mask) == (netInt and mask)
    }

    private fun isIpv4(host: String): Boolean = ipv4ToInt(host) != null

    private fun ipv4ToInt(ip: String): Int? {
        if (!IPV4_REGEX.matches(ip)) return null
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var acc = 0
        for (p in parts) {
            val octet = p.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            acc = (acc shl 8) or octet
        }
        return acc
    }

    private fun stripSchemeAndPath(pattern: String): String =
        pattern.substringAfter("://", pattern).substringBefore('/').substringBefore('?').substringBefore('#').trimEnd('.')

    private fun extractTargetsFromTokens(tokens: List<String>, tool: String): List<String> {
        val found = mutableListOf<String>()
        var i = 1
        while (i < tokens.size) {
            val tok = tokens[i]
            when {
                tok == "-connect" && i + 1 < tokens.size -> {
                    found += tokens[i + 1].substringBefore(':')
                    i += 2
                    continue
                }
                tok == "-servername" && i + 1 < tokens.size -> {
                    found += tokens[i + 1]
                    i += 2
                    continue
                }
                tok in setOf("-d", "-u", "--url", "--domain") && i + 1 < tokens.size -> {
                    found += tokens[i + 1]
                    i += 2
                    continue
                }
                tok.startsWith("http://", ignoreCase = true) || tok.startsWith("https://", ignoreCase = true) -> {
                    found += tok
                }
                !tok.startsWith("-") && !tok.startsWith("+") && (DOMAIN_TOKEN_REGEX.matches(tok.lowercase(Locale.ROOT).substringBefore(':')) || isIpv4(tok)) -> {
                    // Ignore pure numeric flags like top-ports or timeout already after -flag
                    val prev = tokens.getOrNull(i - 1)
                    if (tool != "openssl" || prev == null || prev !in setOf("-max_time")) {
                        found += tok
                    }
                }
            }
            i++
        }
        return found.distinct()
    }

    internal fun tokenize(cmd: String): List<String> {
        val result = mutableListOf<String>()
        val buf = StringBuilder()
        var quote: Char? = null
        for (ch in cmd) {
            when {
                quote != null -> {
                    if (ch == quote) quote = null else buf.append(ch)
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch.isWhitespace() -> {
                    if (buf.isNotEmpty()) {
                        result += buf.toString()
                        buf.setLength(0)
                    }
                }
                else -> buf.append(ch)
            }
        }
        if (buf.isNotEmpty()) result += buf.toString()
        return result
    }

    @Suppress("unused")
    private fun resolveHostHint(host: String): Boolean = runCatching { InetAddress.getByName(host) != null }.getOrDefault(false)
}
