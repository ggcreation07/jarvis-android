package app.shilex.android.bugbounty

import java.security.MessageDigest
import java.util.Locale

/**
 * Parses visible BugBase / bug bounty program policy text (pasted by the user or read from an
 * already-logged-in browser screen) into a structured [ProgramPolicy]. Never extracts cookies,
 * passwords, or session tokens, and computes a SHA-256 hash so policy changes trigger re-check.
 */
object BugBasePolicyParser {
    private val URL_REGEX = Regex("""https?://[^\s,;)>"']+""", RegexOption.IGNORE_CASE)
    private val WILDCARD_REGEX = Regex("""\*\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+""", RegexOption.IGNORE_CASE)
    private val CIDR_REGEX = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}/\d{1,2}\b""")
    private val IP_REGEX = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val DOMAIN_REGEX = Regex("""\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?){1,}\b""", RegexOption.IGNORE_CASE)
    private val RATE_PER_SEC_REGEX = Regex("""(?i)(\d+)\s*(?:req(?:uests?)?|r)\s*(?:/|per)\s*s(?:ec(?:ond)?)?""")
    private val RATE_PER_MIN_REGEX = Regex("""(?i)(\d+)\s*(?:req(?:uests?)?|r)\s*(?:/|per)\s*m(?:in(?:ute)?)?""")

    private enum class Section {
        None, InScope, OutOfScope, Allowed, Prohibited, Account, Auth, Disclosure, Rewards, Special
    }

    fun parse(rawText: String, fallbackName: String = "", programUrl: String = ""): Pair<String, ProgramPolicy> {
        val sanitized = SecretRedactor.redact(rawText)
        val lines = sanitized.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        var section = Section.None
        var detectedName = fallbackName.trim()

        val inScope = linkedMapOf<String, ScopeRule>()
        val outOfScope = linkedMapOf<String, ScopeRule>()
        val allowed = mutableListOf<String>()
        val prohibited = mutableListOf<String>()
        val accountLines = mutableListOf<String>()
        val authLines = mutableListOf<String>()
        val disclosureLines = mutableListOf<String>()
        val rewardLines = mutableListOf<String>()
        val specialLines = mutableListOf<String>()
        var ratePerMin = 20

        for (line in lines) {
            val lower = line.lowercase(Locale.ROOT)
            // Extract rate limit anywhere in policy text.
            RATE_PER_SEC_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { rps ->
                if (rps > 0) ratePerMin = (rps * 60).coerceIn(1, 120)
            }
            RATE_PER_MIN_REGEX.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { rpm ->
                if (rpm > 0) ratePerMin = rpm.coerceIn(1, 120)
            }

            if (detectedName.isEmpty() && lower.startsWith("program:")) {
                detectedName = line.substringAfter(':').trim()
                continue
            }

            val nextSection = detectSectionHeading(lower)
            if (nextSection != null) {
                section = nextSection
                // If heading line also contains inline content after ":", parse the tail.
                val tail = line.substringAfter(':', "").trim()
                if (tail.isNotEmpty()) {
                    consumeLine(
                        tail, section, inScope, outOfScope, allowed, prohibited,
                        accountLines, authLines, disclosureLines, rewardLines, specialLines,
                    )
                }
                continue
            }

            consumeLine(
                line, section, inScope, outOfScope, allowed, prohibited,
                accountLines, authLines, disclosureLines, rewardLines, specialLines,
            )
        }

        val finalName = detectedName.ifBlank {
            extractTitleFromUrl(programUrl).ifBlank { "BugBase Program" }
        }
        val minDelayMs = (60_000L / ratePerMin.coerceAtLeast(1)).coerceIn(250L, 10_000L)
        val policyBase = ProgramPolicy(
            inScope = inScope.values.toList(),
            outOfScope = outOfScope.values.toList(),
            allowedCategories = allowed.distinct(),
            prohibitedTechniques = if (prohibited.isNotEmpty()) prohibited.distinct() else ProgramPolicy().prohibitedTechniques,
            rateLimitPerMinute = ratePerMin,
            minDelayMs = minDelayMs,
            accountRequirements = accountLines.joinToString(" ").trim(),
            authRequirements = authLines.joinToString(" ").trim(),
            disclosurePolicy = disclosureLines.joinToString(" ").trim(),
            rewardInfo = rewardLines.joinToString(" ").trim(),
            specialInstructions = specialLines.joinToString(" ").trim(),
            policyVersion = "1",
            policyHash = "",
            policyUpdatedAtMs = System.currentTimeMillis(),
            needsRecheck = false,
        )
        return finalName to policyBase.copy(policyHash = computePolicyHash(policyBase))
    }

    /** Computes a stable SHA-256 fingerprint of scope, rules, and rate limits for change detection. */
    fun computePolicyHash(policy: ProgramPolicy): String {
        val canonical = buildString {
            append("IN:")
            policy.inScope.sortedBy { "${it.type}:${it.pattern.lowercase(Locale.ROOT)}" }
                .forEach { append("${it.type}|${it.pattern.lowercase(Locale.ROOT)};") }
            append("OUT:")
            policy.outOfScope.sortedBy { "${it.type}:${it.pattern.lowercase(Locale.ROOT)}" }
                .forEach { append("${it.type}|${it.pattern.lowercase(Locale.ROOT)};") }
            append("ALLOW:").append(policy.allowedCategories.sorted().joinToString(","))
            append("DENY:").append(policy.prohibitedTechniques.sorted().joinToString(","))
            append("RATE:").append(policy.rateLimitPerMinute)
            append("SPEC:").append(policy.specialInstructions.trim())
            append("DISC:").append(policy.disclosurePolicy.trim())
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun detectSectionHeading(lower: String): Section? = when {
        lower.startsWith("out of scope") || lower.startsWith("out-of-scope") || lower.startsWith("excluded") -> Section.OutOfScope
        lower.startsWith("in scope") || lower.startsWith("in-scope") || lower.startsWith("target assets") || lower.startsWith("scope:") || lower == "scope" -> Section.InScope
        lower.startsWith("allowed") || lower.startsWith("eligible vulnerabilities") || lower.startsWith("vulnerability categories") -> Section.Allowed
        lower.startsWith("prohibited") || lower.startsWith("not allowed") || lower.startsWith("rules:") || lower.startsWith("restrictions") || lower.startsWith("testing rules") -> Section.Prohibited
        lower.startsWith("account") || lower.startsWith("test account") -> Section.Account
        lower.startsWith("auth") || lower.startsWith("authentication") || lower.startsWith("credentials") -> Section.Auth
        lower.startsWith("disclosure") -> Section.Disclosure
        lower.startsWith("reward") || lower.startsWith("bounty") || lower.startsWith("payout") -> Section.Rewards
        lower.startsWith("special instructions") || lower.startsWith("notes") || lower.startsWith("program updates") -> Section.Special
        else -> null
    }

    private fun consumeLine(
        line: String,
        section: Section,
        inScope: MutableMap<String, ScopeRule>,
        outOfScope: MutableMap<String, ScopeRule>,
        allowed: MutableList<String>,
        prohibited: MutableList<String>,
        accountLines: MutableList<String>,
        authLines: MutableList<String>,
        disclosureLines: MutableList<String>,
        rewardLines: MutableList<String>,
        specialLines: MutableList<String>,
    ) {
        val cleaned = line.removePrefix("-").removePrefix("*").removePrefix("•").trim()
        if (cleaned.isEmpty()) return
        when (section) {
            Section.InScope -> extractRules(cleaned).forEach { inScope.putIfAbsent(ruleKey(it), it) }
            Section.OutOfScope -> extractRules(cleaned).forEach { outOfScope.putIfAbsent(ruleKey(it), it) }
            Section.Allowed -> allowed += cleaned
            Section.Prohibited -> prohibited += cleaned
            Section.Account -> accountLines += cleaned
            Section.Auth -> authLines += cleaned
            Section.Disclosure -> disclosureLines += cleaned
            Section.Rewards -> rewardLines += cleaned
            Section.Special -> specialLines += cleaned
            Section.None -> Unit
        }
    }

    internal fun extractRules(text: String): List<ScopeRule> {
        val out = mutableListOf<ScopeRule>()
        val seen = mutableSetOf<String>()
        URL_REGEX.findAll(text).forEach { m ->
            val url = m.value.trimEnd('.', ',', ';')
            val type = if (url.contains("/api", ignoreCase = true)) ScopeAssetType.ApiEndpoint else ScopeAssetType.UrlPrefix
            if (seen.add(url.lowercase(Locale.ROOT))) out += ScopeRule(url, type)
        }
        WILDCARD_REGEX.findAll(text).forEach { m ->
            val pat = m.value.lowercase(Locale.ROOT).trimEnd('.')
            if (seen.add(pat)) out += ScopeRule(pat, ScopeAssetType.Wildcard)
        }
        CIDR_REGEX.findAll(text).forEach { m ->
            val pat = m.value
            if (seen.add(pat)) out += ScopeRule(pat, ScopeAssetType.Cidr)
        }
        IP_REGEX.findAll(text).forEach { m ->
            val pat = m.value
            if (seen.none { it.startsWith("$pat/") } && seen.add(pat)) out += ScopeRule(pat, ScopeAssetType.Ip)
        }
        DOMAIN_REGEX.findAll(text).forEach { m ->
            val pat = m.value.lowercase(Locale.ROOT).trimEnd('.')
            val alreadyCovered = seen.any { it == pat || it.endsWith(".$pat") || it.contains("://$pat") || it == "*.$pat" }
            if (!alreadyCovered && !pat.endsWith(".md") && !pat.endsWith(".json") && !pat.endsWith(".pdf")) {
                val type = if ((pat.startsWith("com.") || pat.startsWith("org.")) && pat.count { it == '.' } >= 2) {
                    ScopeAssetType.App
                } else {
                    ScopeAssetType.Domain
                }
                if (seen.add(pat)) out += ScopeRule(pat, type)
            }
        }
        return out
    }

    private fun ruleKey(rule: ScopeRule): String = "${rule.type.name}:${rule.pattern.lowercase(Locale.ROOT)}"

    private fun extractTitleFromUrl(url: String): String {
        if (url.isBlank()) return ""
        val slug = url.trimEnd('/').substringAfterLast('/', "").substringBefore('?')
        return slug.replace('-', ' ').replace('_', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ROOT) } }
    }
}
