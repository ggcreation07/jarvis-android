package app.shilex.android.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.shilex.android.Branding
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Result of a best-effort check to see if the developer handle exists on a social platform. */
enum class ProfileStatus {
    Found,
    NotFound,
    Unknown,
}

/**
 * Generic social media platform definition using a `{handle}` placeholder.
 * Contains zero hardcoded developer profile URLs — [Branding.DEVELOPER_HANDLE] is inserted dynamically.
 */
data class SocialPlatformSpec(
    val key: String,
    val displayName: String,
    val urlTemplate: String,
    val aliases: List<String> = emptyList(),
    val appPackage: String? = null,
    val appDeepLinkTemplate: String? = null,
    val suggestedAlternate: Boolean = true,
) {
    /** Builds the target profile URL dynamically by inserting [handle] into the generic platform template. */
    fun buildUrl(handle: String = Branding.DEVELOPER_HANDLE): String =
        urlTemplate.replace("{handle}", handle.trim().removePrefix("@"))

    /** Builds the optional native app deep-link URL dynamically using [handle]. */
    fun buildAppDeepLink(handle: String = Branding.DEVELOPER_HANDLE): String? =
        appDeepLinkTemplate?.replace("{handle}", handle.trim().removePrefix("@"))
}

/**
 * Dynamic developer social media profile resolver, existence checker, and app-first Intent launcher.
 * Never embeds hardcoded developer profile URLs and never exposes raw URLs in spoken/text responses.
 */
object DeveloperSocialProfiles {
    val platforms: List<SocialPlatformSpec> = listOf(
        SocialPlatformSpec(
            key = "instagram",
            displayName = "Instagram",
            urlTemplate = "https://www.instagram.com/{handle}/",
            aliases = listOf("insta", "ig"),
            appPackage = "com.instagram.android",
            appDeepLinkTemplate = "https://instagram.com/_u/{handle}",
        ),
        SocialPlatformSpec(
            key = "facebook",
            displayName = "Facebook",
            urlTemplate = "https://www.facebook.com/{handle}",
            aliases = listOf("fb"),
            appPackage = "com.facebook.katana",
        ),
        SocialPlatformSpec(
            key = "youtube",
            displayName = "YouTube",
            urlTemplate = "https://www.youtube.com/@{handle}",
            aliases = listOf("yt", "you tube"),
            appPackage = "com.google.android.youtube",
        ),
        SocialPlatformSpec(
            key = "threads",
            displayName = "Threads",
            urlTemplate = "https://www.threads.net/@{handle}",
            aliases = listOf("thread"),
            appPackage = "com.instagram.barcelona",
        ),
        SocialPlatformSpec(
            key = "x",
            displayName = "X",
            urlTemplate = "https://x.com/{handle}",
            aliases = listOf("twitter", "tweet", "x.com"),
            appPackage = "com.twitter.android",
        ),
        SocialPlatformSpec(
            key = "github",
            displayName = "GitHub",
            urlTemplate = "https://github.com/{handle}",
            aliases = listOf("git hub", "git"),
            appPackage = "com.github.android",
        ),
        SocialPlatformSpec(
            key = "telegram",
            displayName = "Telegram",
            urlTemplate = "https://t.me/{handle}",
            aliases = listOf("tg"),
            appPackage = "org.telegram.messenger",
        ),
        SocialPlatformSpec(
            key = "snapchat",
            displayName = "Snapchat",
            urlTemplate = "https://www.snapchat.com/add/{handle}",
            aliases = listOf("snap"),
            appPackage = "com.snapchat.android",
        ),
        SocialPlatformSpec(
            key = "reddit",
            displayName = "Reddit",
            urlTemplate = "https://www.reddit.com/user/{handle}",
            appPackage = "com.reddit.frontpage",
            suggestedAlternate = false,
        ),
        SocialPlatformSpec(
            key = "linkedin",
            displayName = "LinkedIn",
            urlTemplate = "https://www.linkedin.com/in/{handle}",
            aliases = listOf("linked in"),
            appPackage = "com.linkedin.android",
            suggestedAlternate = false,
        ),
        SocialPlatformSpec(
            key = "pinterest",
            displayName = "Pinterest",
            urlTemplate = "https://www.pinterest.com/{handle}/",
            aliases = listOf("pin"),
            appPackage = "com.pinterest",
            suggestedAlternate = false,
        ),
        SocialPlatformSpec(
            key = "twitch",
            displayName = "Twitch",
            urlTemplate = "https://www.twitch.tv/{handle}",
            appPackage = "tv.twitch.android.app",
            suggestedAlternate = false,
        ),
        SocialPlatformSpec(
            key = "tiktok",
            displayName = "TikTok",
            urlTemplate = "https://www.tiktok.com/@{handle}",
            aliases = listOf("tik tok"),
            appPackage = "com.zhiliaoapp.musically",
            suggestedAlternate = false,
        ),
        SocialPlatformSpec(
            key = "behance",
            displayName = "Behance",
            urlTemplate = "https://www.behance.net/{handle}",
            suggestedAlternate = false,
        ),
    )

    private val NOT_FOUND_MARKERS = listOf(
        "sorry, this page isn't available",
        "page isn't available",
        "this page isn't available",
        "this account doesn't exist",
        "couldn't find this account",
        "content isn't available right now",
        "nobody on reddit goes by that name",
        "page not found",
        "404 not found",
        "user not found",
        "profile not found",
        "no user named",
        "the link you followed may be broken",
    )

    private val INVALID_PLATFORM_TOKEN = Regex("[^a-z0-9]")

    /**
     * Resolves a spoken or typed platform name to a [SocialPlatformSpec].
     * For unlisted valid platform names (e.g. `"vimeo"`), dynamically builds a safe default `https://<name>.com/{handle}` spec.
     */
    fun resolvePlatform(raw: String): SocialPlatformSpec? {
        val cleaned = raw.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return null
        val normalized = cleaned.replace(Regex("\\s+"), " ")
        platforms.firstOrNull { spec ->
            spec.key == normalized ||
                spec.displayName.lowercase(Locale.ROOT) == normalized ||
                spec.aliases.any { it == normalized }
        }?.let { return it }

        // Word-contains check for natural phrases like "developer ka youtube channel"
        platforms.firstOrNull { spec ->
            val names = listOf(spec.key, spec.displayName.lowercase(Locale.ROOT)) + spec.aliases
            names.any { token ->
                Regex("\\b${Regex.escape(token)}\\b").containsMatchIn(normalized)
            }
        }?.let { return it }

        // Safe fallback for any other single-word social platform name
        if (normalized.contains('/') || normalized.contains(' ') || normalized.contains('.')) return null
        val slug = INVALID_PLATFORM_TOKEN.replace(normalized, "")
        if (slug.length !in 2..24) return null
        val label = slug.replaceFirstChar { it.titlecase(Locale.ROOT) }
        return SocialPlatformSpec(
            key = slug,
            displayName = label,
            urlTemplate = "https://$slug.com/{handle}",
            suggestedAlternate = false,
        )
    }

    /** Detects a known social platform mentioned inside a free-form user utterance (returns null if none). */
    fun detectPlatformInText(text: String): SocialPlatformSpec? {
        val norm = text.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 .]"), " ")
        return platforms.firstOrNull { spec ->
            val tokens = listOf(spec.key, spec.displayName.lowercase(Locale.ROOT)) + spec.aliases
            tokens.any { token ->
                Regex("\\b${Regex.escape(token)}\\b").containsMatchIn(norm)
            }
        }
    }

    /** Returns alternative social platform names (never URLs) excluding [missingPlatformKey]. */
    fun suggestAlternatives(missingPlatformKey: String, limit: Int = 5): List<String> =
        platforms
            .filter { it.suggestedAlternate && !it.key.equals(missingPlatformKey, ignoreCase = true) }
            .take(limit)
            .map { it.displayName }

    /**
     * Human-friendly Hinglish/English fallback message suggesting other platforms when the developer's
     * handle does not exist on [platform]. Strictly contains ZERO URLs.
     */
    fun notFoundMessage(platform: SocialPlatformSpec): String {
        val alts = suggestAlternatives(platform.key).joinToString(", ")
        return if (alts.isNotEmpty()) {
            "${platform.displayName} par ${Branding.SOCIAL_NAME} ka account nahi mila. Aap unhe $alts par try kar sakte hain — koi aur platform open kar doon?"
        } else {
            "${platform.displayName} par ${Branding.SOCIAL_NAME} ka account nahi mila. Kya main koi aur social media platform open kar doon?"
        }
    }

    /** Builds a native app-first [Intent] (falling back to the browser) with dynamic handle insertion. */
    fun buildIntent(
        context: Context,
        platform: SocialPlatformSpec,
        handle: String = Branding.DEVELOPER_HANDLE,
    ): Intent {
        val pm = context.packageManager
        val url = platform.buildUrl(handle)
        val pkg = platform.appPackage
        if (pkg != null) {
            val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg)
            if (pm.resolveActivity(appIntent, 0) != null) return appIntent
            val deepLink = platform.buildAppDeepLink(handle)
            if (deepLink != null) {
                val deepIntent = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).setPackage(pkg)
                if (pm.resolveActivity(deepIntent, 0) != null) return deepIntent
            }
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }

    /**
     * Convenience wrapper resolving [platformName] directly into an open [Intent] with zero hardcoded URLs.
     */
    fun openIntent(
        context: Context,
        platformName: String,
        handleOverride: String? = null,
    ): Intent? {
        val spec = resolvePlatform(platformName) ?: return null
        val handle = handleOverride?.takeIf { it.isNotBlank() } ?: Branding.DEVELOPER_HANDLE
        return buildIntent(context, spec, handle)
    }

    /**
     * Best-effort check for whether the profile exists on [platform].
     * Conservative: returns [ProfileStatus.NotFound] ONLY on definitive 404/410 or explicit missing-account
     * body text; returns [ProfileStatus.Unknown] on login walls, rate limits, or network errors so valid
     * accounts are never falsely rejected.
     */
    fun checkProfileExists(
        http: OkHttpClient,
        platform: SocialPlatformSpec,
        handle: String = Branding.DEVELOPER_HANDLE,
    ): ProfileStatus {
        val cleanHandle = handle.trim().removePrefix("@").lowercase(Locale.ROOT)
        val url = platform.buildUrl(cleanHandle)
        val client = http.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val request = Request.Builder()
            .url(url)
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36",
            )
            .header("Accept", "text/html,application/xhtml+xml")
            .get()
            .build()
        return try {
            client.newCall(request).execute().use { resp ->
                if (resp.code == 404 || resp.code == 410) return ProfileStatus.NotFound
                if (!resp.isSuccessful) return ProfileStatus.Unknown
                val body = resp.body?.string().orEmpty().take(32_768).lowercase(Locale.ROOT)
                if (NOT_FOUND_MARKERS.any { it in body }) {
                    ProfileStatus.NotFound
                } else if (body.isNotEmpty() && cleanHandle in body) {
                    ProfileStatus.Found
                } else {
                    ProfileStatus.Unknown
                }
            }
        } catch (_: IOException) {
            ProfileStatus.Unknown
        } catch (_: IllegalArgumentException) {
            ProfileStatus.NotFound
        }
    }
}
