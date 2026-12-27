package app.shilex.android.bugbounty

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

/** Structured, strictly evidence-based output from safe HTTP/TLS header analysis. */
data class HttpAnalysisReport(
    val target: String,
    val statusLine: String,
    val tlsSummary: String,
    val technologies: List<String>,
    val missingSecurityHeaders: List<String>,
    val observations: List<String>,
    val redirectOutOfScopeWarning: String? = null,
    val redactedHeaders: String,
)

/**
 * Performs read-only HTTP header, TLS, CORS, cookie-flag, and technology fingerprinting checks
 * without auto-following redirects and without consuming Gemini API quota.
 * Never marks anything as Confirmed — only produces factual observations & Potential leads.
 */
object SafeHttpAnalyzer {
    private val ssrfSafeDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (ScopeProtectionEngine.isRestrictedHostOrIp(hostname)) {
                throw UnknownHostException("Blocked restricted host: $hostname")
            }
            val addresses = Dns.SYSTEM.lookup(hostname)
            val blocked = addresses.firstOrNull { ScopeProtectionEngine.isRestrictedAddress(it) }
            if (blocked != null) {
                throw UnknownHostException("Blocked connection to internal/loopback/link-local IP for $hostname")
            }
            return addresses
        }
    }

    private val safeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ssrfSafeDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val SECURITY_HEADERS = listOf(
        "strict-transport-security",
        "content-security-policy",
        "x-content-type-options",
        "x-frame-options",
        "referrer-policy",
        "permissions-policy",
    )

    suspend fun inspectTarget(
        rawTarget: String,
        program: BugBountyProgram?,
        rateLimiter: RateLimitTracker,
    ): Result<HttpAnalysisReport> = withContext(Dispatchers.IO) {
        val url = if (rawTarget.startsWith("http://", ignoreCase = true) || rawTarget.startsWith("https://", ignoreCase = true)) {
            rawTarget.trim()
        } else {
            "https://${rawTarget.trim()}"
        }
        val scopeVerdict = ScopeProtectionEngine.validateTarget(url, program)
        if (scopeVerdict is ScopeVerdict.Blocked) {
            return@withContext Result.failure(SecurityException(scopeVerdict.reason))
        }
        if (program != null) {
            rateLimiter.checkAndAcquire(program)?.let { limit ->
                if (limit is ScopeVerdict.Blocked) {
                    return@withContext Result.failure(IllegalStateException(limit.reason))
                }
            }
        }
        runCatching {
            val request = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "JARVIS-Authorized-Recon/1.0")
                .build()
            safeClient.newCall(request).execute().use { resp ->
                val headersMap = linkedMapOf<String, MutableList<String>>()
                for (i in 0 until resp.headers.size) {
                    val k = resp.headers.name(i).lowercase(Locale.ROOT)
                    headersMap.getOrPut(k) { mutableListOf() }.add(resp.headers.value(i))
                }
                val tlsInfo = resp.handshake?.let { hs ->
                    val cn = hs.peerPrincipal?.name ?: "unknown"
                    "TLS ${hs.tlsVersion.javaName}, cipher=${hs.cipherSuite.javaName}, subject=$cn"
                } ?: if (url.startsWith("https://", ignoreCase = true)) "TLS details unavailable" else "Plain HTTP (no TLS)"

                buildReport(
                    target = url,
                    statusLine = "HTTP ${resp.code} ${resp.message}".trim(),
                    tlsSummary = tlsInfo,
                    headers = headersMap,
                    program = program,
                )
            }
        }
    }

    /** Offline analyzer for user-pasted HTTP response headers/snippets (zero network calls). */
    fun analyzePastedResponse(rawResponse: String, program: BugBountyProgram?, targetHint: String = ""): HttpAnalysisReport {
        val lines = rawResponse.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val statusLine = lines.firstOrNull { it.startsWith("HTTP/", ignoreCase = true) } ?: "Status line not provided"
        val headers = linkedMapOf<String, MutableList<String>>()
        for (line in lines) {
            val idx = line.indexOf(':')
            if (idx > 0 && !line.startsWith("HTTP/", ignoreCase = true)) {
                val key = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                val value = line.substring(idx + 1).trim()
                headers.getOrPut(key) { mutableListOf() }.add(value)
            }
        }
        return buildReport(
            target = targetHint.ifBlank { "pasted response" },
            statusLine = statusLine,
            tlsSummary = if (targetHint.startsWith("http://", ignoreCase = true)) "Plain HTTP (no TLS)" else "Not available (offline response analysis)",
            headers = headers,
            program = program,
        )
    }

    internal fun buildReport(
        target: String,
        statusLine: String,
        tlsSummary: String,
        headers: Map<String, List<String>>,
        program: BugBountyProgram?,
    ): HttpAnalysisReport {
        val missing = SECURITY_HEADERS.filter { it !in headers.keys }
        val techs = buildList {
            headers["server"]?.forEach { add("Server: $it") }
            headers["x-powered-by"]?.forEach { add("X-Powered-By: $it") }
            headers["via"]?.forEach { add("Via: $it") }
            if ("cf-ray" in headers) add("CDN: Cloudflare")
        }
        val observations = mutableListOf<String>()
        if (missing.isNotEmpty()) {
            observations += "Missing recommended security headers (Needs Verification for impact): ${missing.joinToString(", ")}."
        }
        val acao = headers["access-control-allow-origin"]?.firstOrNull()
        val acac = headers["access-control-allow-credentials"]?.firstOrNull()
        if (acao == "*" && acac.equals("true", ignoreCase = true)) {
            observations += "Potential CORS misconfiguration: ACAO='*' combined with Allow-Credentials='true' (Needs Verification)."
        } else if (acao == "*") {
            observations += "Note: Wildcard CORS ACAO='*' observed (usually Info unless sensitive data is returned)."
        }
        headers["set-cookie"]?.forEach { cookie ->
            val name = cookie.substringBefore('=', "cookie").trim()
            val lower = cookie.lowercase(Locale.ROOT)
            val missingFlags = buildList {
                if ("secure" !in lower) add("Secure")
                if ("httponly" !in lower) add("HttpOnly")
                if ("samesite" !in lower) add("SameSite")
            }
            if (missingFlags.isNotEmpty()) {
                observations += "Cookie '$name' missing flags: ${missingFlags.joinToString(", ")} (Needs Verification — cookie value redacted)."
            }
        }
        var redirectWarning: String? = null
        headers["location"]?.firstOrNull()?.let { loc ->
            if (loc.startsWith("http://", ignoreCase = true) || loc.startsWith("https://", ignoreCase = true)) {
                val verdict = ScopeProtectionEngine.validateDiscoveredAsset(loc, program, "HTTP redirect")
                if (verdict is ScopeVerdict.Blocked) {
                    redirectWarning = "Redirect target '$loc' is NOT in scope — stopped before following. ${verdict.reason}"
                    observations += redirectWarning!!
                }
            }
        }
        if (techs.isNotEmpty()) {
            observations += "Technology disclosure headers visible (${techs.size}); informational unless tied to a vulnerable version."
        }
        if (observations.isEmpty()) {
            observations += "No obvious header/CORS/cookie issues spotted in this response. Manual logic/auth review is still recommended."
        }
        val redacted = buildString {
            appendLine(statusLine)
            headers.forEach { (k, vals) ->
                vals.forEach { v ->
                    val line = "$k: $v"
                    appendLine(SecretRedactor.redact(line))
                }
            }
        }.trim()
        return HttpAnalysisReport(
            target = target,
            statusLine = statusLine,
            tlsSummary = tlsSummary,
            technologies = techs,
            missingSecurityHeaders = missing,
            observations = observations,
            redirectOutOfScopeWarning = redirectWarning,
            redactedHeaders = redacted,
        )
    }
}
