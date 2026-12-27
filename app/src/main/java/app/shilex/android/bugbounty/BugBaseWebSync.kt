package app.shilex.android.bugbounty

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONTokener

sealed interface BugBaseFetchResult {
    data class Success(
        val programName: String,
        val finalUrl: String,
        val readableText: String,
        val policy: ProgramPolicy,
    ) : BugBaseFetchResult

    data class NeedsBrowserLogin(
        val targetUrl: String,
        val reason: String,
    ) : BugBaseFetchResult

    data class Error(val reason: String) : BugBaseFetchResult
}

data class BugBaseBrowserExtraction(
    val title: String,
    val url: String,
    val visibleText: String,
)

/**
 * Connects BugBase (and public HTTPS bug bounty program pages) safely:
 * - Never touches passwords, cookies, or session tokens.
 * - Enforces HTTPS-only + SSRF host/IP blocking before HTTP fetches and on redirects.
 * - Converts visible HTML / WebView DOM text into redacted scope rules via [BugBasePolicyParser].
 */
object BugBaseWebSync {
    const val DEFAULT_BUGBASE_URL = "https://bugbase.ai/"
    private const val MAX_HTML_CHARS = 524_288
    private const val MAX_REDIRECTS = 3

    /**
     * Read-only JS evaluated inside the user-controlled In-App BugBase Browser strictly when
     * the user taps "Sync This Page Scope". Never accesses cookies, storage, or input fields.
     */
    const val READ_VISIBLE_PAGE_JS =
        "(function(){var t=(document.body&&document.body.innerText)?document.body.innerText:'';" +
            "return JSON.stringify({title:document.title||'',url:window.location.href||'',text:t.slice(0,60000)});})();"

    private val ssrfSafeDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (ScopeProtectionEngine.isRestrictedHostOrIp(hostname)) {
                throw UnknownHostException("Blocked restricted host: $hostname")
            }
            val addresses = Dns.SYSTEM.lookup(hostname)
            if (addresses.any { ScopeProtectionEngine.isRestrictedAddress(it) }) {
                throw UnknownHostException("Blocked internal or link-local IP for $hostname")
            }
            return addresses
        }
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ssrfSafeDns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun normalizeAndValidateUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Enter a BugBase HTTPS URL first."))
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") ||
            lower.startsWith("file:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("content:")
        ) {
            return Result.failure(SecurityException("Only HTTPS URLs are allowed for BugBase."))
        }
        val candidate = if (lower.startsWith("https://")) trimmed else "https://$trimmed"
        val parsed = candidate.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid BugBase URL format."))
        if (!parsed.isHttps) {
            return Result.failure(SecurityException("Only HTTPS URLs are allowed for BugBase."))
        }
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return Result.failure(SecurityException("Credentials must not be embedded in the URL."))
        }
        if (ScopeProtectionEngine.isRestrictedHostOrIp(parsed.host)) {
            return Result.failure(SecurityException("Blocked restricted or local address: ${parsed.host}"))
        }
        return Result.success(parsed.toString())
    }

    fun isAllowedWebViewUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty()
        if (!u.startsWith("https://", ignoreCase = true)) return false
        val parsed = u.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && !ScopeProtectionEngine.isRestrictedHostOrIp(parsed.host)
    }

    suspend fun fetchPublicProgramPage(rawUrl: String): BugBaseFetchResult = withContext(Dispatchers.IO) {
        val initial = normalizeAndValidateUrl(rawUrl).getOrElse { err ->
            return@withContext BugBaseFetchResult.Error(err.message ?: "Invalid URL.")
        }
        var currentUrl = initial
        var redirects = 0
        while (true) {
            val req = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", "JARVIS-BugBase-Sync/1.0")
                .header("Accept", "text/html,application/xhtml+xml,text/plain")
                .build()
            val outcome = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isRedirect) {
                        val loc = resp.header("Location").orEmpty()
                        val resolved = currentUrl.toHttpUrlOrNull()?.resolve(loc)?.toString() ?: loc
                        val validated = normalizeAndValidateUrl(resolved)
                        if (validated.isFailure) {
                            return@use BugBaseFetchResult.Error(
                                validated.exceptionOrNull()?.message ?: "Blocked unsafe redirect.",
                            )
                        }
                        val nextUrl = validated.getOrThrow()
                        if (nextUrl.contains("/login", ignoreCase = true) ||
                            nextUrl.contains("/signin", ignoreCase = true) ||
                            nextUrl.contains("/auth", ignoreCase = true)
                        ) {
                            return@use BugBaseFetchResult.NeedsBrowserLogin(
                                targetUrl = initial,
                                reason = "This BugBase page requires login. Open In-App BugBase Browser, log in, and tap Sync.",
                            )
                        }
                        if (redirects >= MAX_REDIRECTS) {
                            return@use BugBaseFetchResult.Error("Too many redirects while fetching BugBase page.")
                        }
                        currentUrl = nextUrl
                        redirects++
                        return@use null
                    }
                    if (resp.code == 401 || resp.code == 403) {
                        return@use BugBaseFetchResult.NeedsBrowserLogin(
                            targetUrl = currentUrl,
                            reason = "BugBase returned HTTP ${resp.code}. Log in inside the In-App BugBase Browser and tap Sync.",
                        )
                    }
                    if (!resp.isSuccessful) {
                        return@use BugBaseFetchResult.Error("BugBase returned HTTP ${resp.code}. Open it in the In-App Browser instead.")
                    }
                    val html = resp.body?.string()?.take(MAX_HTML_CHARS).orEmpty()
                    val rawTitle = extractHtmlTitle(html)
                    val readable = htmlToReadableText(html)
                    val (parsedName, parsedPolicy) = BugBasePolicyParser.parse(
                        rawText = readable,
                        fallbackName = rawTitle,
                        programUrl = currentUrl,
                    )
                    if (parsedPolicy.inScope.isEmpty() && looksLikeJsAppOrLogin(readable, html)) {
                        BugBaseFetchResult.NeedsBrowserLogin(
                            targetUrl = currentUrl,
                            reason = "BugBase loads program scope dynamically after page render/login. Open In-App BugBase Browser and tap Sync on the program page.",
                        )
                    } else if (readable.length < 40) {
                        BugBaseFetchResult.NeedsBrowserLogin(
                            targetUrl = currentUrl,
                            reason = "No visible policy text found directly. Open In-App BugBase Browser and tap Sync.",
                        )
                    } else {
                        BugBaseFetchResult.Success(
                            programName = parsedName,
                            finalUrl = currentUrl,
                            readableText = readable,
                            policy = parsedPolicy,
                        )
                    }
                }
            }.getOrElse { err ->
                BugBaseFetchResult.Error("Could not reach BugBase (${err.javaClass.simpleName}: ${err.message ?: "network error"}).")
            }
            if (outcome != null) return@withContext outcome
        }
        BugBaseFetchResult.Error("Could not fetch BugBase page.")
    }

    fun parseBrowserExtractionJson(rawJsResult: String): Result<BugBaseBrowserExtraction> {
        val trimmed = rawJsResult.trim()
        if (trimmed.isEmpty() || trimmed == "null") {
            return Result.failure(IllegalStateException("Page text is not ready yet. Wait for the page to finish loading."))
        }
        val unwrapped = runCatching {
            val tok = JSONTokener(trimmed).nextValue()
            when (tok) {
                is JSONObject -> tok
                is String -> JSONObject(tok)
                else -> JSONObject(trimmed)
            }
        }.getOrElse {
            return Result.failure(IllegalStateException("Could not read page text from browser."))
        }
        val url = unwrapped.optString("url", "").trim()
        if (!isAllowedWebViewUrl(url)) {
            return Result.failure(SecurityException("Only loaded HTTPS pages can be synced."))
        }
        val title = SecretRedactor.redact(BugBasePolicyParser.cleanProgramTitle(unwrapped.optString("title", "")))
        val text = SecretRedactor.redact(unwrapped.optString("text", "")).trim()
        if (text.length < 10) {
            return Result.failure(IllegalStateException("This page has too little visible text yet. Open a BugBase program page first."))
        }
        return Result.success(BugBaseBrowserExtraction(title = title, url = url, visibleText = text))
    }

    internal fun extractHtmlTitle(html: String): String {
        val match = Regex("""(?is)<title[^>]*>(.*?)</title>""").find(html) ?: return ""
        val decoded = decodeEntities(match.groupValues[1].replace(Regex("""<[^>]+>"""), " "))
        return BugBasePolicyParser.cleanProgramTitle(decoded)
    }

    internal fun htmlToReadableText(html: String): String {
        val noScripts = html
            .replace(Regex("""(?is)<script[^>]*>.*?</script>"""), "\n")
            .replace(Regex("""(?is)<style[^>]*>.*?</style>"""), "\n")
            .replace(Regex("""(?is)<noscript[^>]*>.*?</noscript>"""), "\n")
            .replace(Regex("""(?is)<svg[^>]*>.*?</svg>"""), "\n")
        val withBreaks = noScripts
            .replace(Regex("""(?i)<br\s*/?>"""), "\n")
            .replace(Regex("""(?i)</(?:p|div|li|tr|h[1-6]|section|article|header|footer|td|th)>"""), "\n")
        val stripped = withBreaks.replace(Regex("""<[^>]+>"""), " ")
        val decoded = decodeEntities(stripped)
        val normalized = decoded
            .lineSequence()
            .map { it.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return SecretRedactor.redact(normalized)
    }

    private fun decodeEntities(input: String): String = input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")
        .replace(Regex("""&#(\d+);""")) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }?.let { Character.toChars(it).concatToString() } ?: " "
        }

    private fun looksLikeJsAppOrLogin(readableText: String, rawHtml: String): Boolean {
        val lower = readableText.lowercase(Locale.ROOT)
        if ("enable javascript" in lower || "you need to enable javascript" in lower) return true
        if (("sign in" in lower || "log in" in lower) && readableText.length < 600) return true
        if (rawHtml.contains("__NEXT_DATA__") && readableText.length < 500) return true
        return false
    }
}
