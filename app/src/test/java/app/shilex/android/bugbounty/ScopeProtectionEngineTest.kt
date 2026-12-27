package app.shilex.android.bugbounty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeProtectionEngineTest {
    private fun sampleProgram(
        inScope: List<ScopeRule> = listOf(
            ScopeRule("app.example.com", ScopeAssetType.Domain),
            ScopeRule("*.example.com", ScopeAssetType.Wildcard),
            ScopeRule("https://portal.example.com/api", ScopeAssetType.UrlPrefix),
            ScopeRule("192.0.2.0/24", ScopeAssetType.Cidr),
            ScopeRule("198.51.100.10", ScopeAssetType.Ip),
        ),
        outOfScope: List<ScopeRule> = listOf(
            ScopeRule("admin.example.com", ScopeAssetType.Domain),
            ScopeRule("*.internal.example.com", ScopeAssetType.Wildcard),
            ScopeRule("https://portal.example.com/api/admin", ScopeAssetType.UrlPrefix),
        ),
        needsRecheck: Boolean = false,
        rateLimitPerMinute: Int = 3,
        minDelayMs: Long = 500L,
    ) = BugBountyProgram(
        id = "prog-1",
        name = "Example Bounty",
        policy = ProgramPolicy(
            inScope = inScope,
            outOfScope = outOfScope,
            rateLimitPerMinute = rateLimitPerMinute,
            minDelayMs = minDelayMs,
            needsRecheck = needsRecheck,
        ),
    )

    @Test
    fun exactDomainAndWildcardMatchingAreStrict() {
        val program = sampleProgram(
            inScope = listOf(ScopeRule("*.example.com", ScopeAssetType.Wildcard)),
            outOfScope = emptyList(),
        )
        assertTrue(ScopeProtectionEngine.validateTarget("api.example.com", program) is ScopeVerdict.Allowed)
        assertTrue(ScopeProtectionEngine.validateTarget("a.b.example.com", program) is ScopeVerdict.Allowed)

        // Apex, suffix spoof, prefix spoof, and unrelated domain must all be blocked.
        assertTrue(ScopeProtectionEngine.validateTarget("example.com", program) is ScopeVerdict.Blocked)
        assertTrue(ScopeProtectionEngine.validateTarget("evil-example.com", program) is ScopeVerdict.Blocked)
        assertTrue(ScopeProtectionEngine.validateTarget("example.com.evil.com", program) is ScopeVerdict.Blocked)
        assertTrue(ScopeProtectionEngine.validateTarget("other.org", program) is ScopeVerdict.Blocked)
    }

    @Test
    fun outOfScopeAlwaysOverridesInScope() {
        val program = sampleProgram()
        val adminVerdict = ScopeProtectionEngine.validateTarget("admin.example.com", program)
        assertTrue(adminVerdict is ScopeVerdict.Blocked)
        assertEquals("out_of_scope", (adminVerdict as ScopeVerdict.Blocked).code)

        val internalVerdict = ScopeProtectionEngine.validateTarget("db.internal.example.com", program)
        assertTrue(internalVerdict is ScopeVerdict.Blocked)
        assertEquals("out_of_scope", (internalVerdict as ScopeVerdict.Blocked).code)

        val apiAdmin = ScopeProtectionEngine.validateTarget("https://portal.example.com/api/admin/users", program)
        assertTrue(apiAdmin is ScopeVerdict.Blocked)
        assertEquals("out_of_scope", (apiAdmin as ScopeVerdict.Blocked).code)
    }

    @Test
    fun urlPrefixAndCidrAndIpMatchingRespectBoundaries() {
        val program = sampleProgram(
            inScope = listOf(
                ScopeRule("https://portal.example.com/api", ScopeAssetType.UrlPrefix),
                ScopeRule("192.0.2.0/24", ScopeAssetType.Cidr),
                ScopeRule("198.51.100.10", ScopeAssetType.Ip),
            ),
            outOfScope = emptyList(),
        )
        assertTrue(ScopeProtectionEngine.validateTarget("https://portal.example.com/api", program) is ScopeVerdict.Allowed)
        assertTrue(ScopeProtectionEngine.validateTarget("https://portal.example.com/api/v1/items", program) is ScopeVerdict.Allowed)
        assertTrue(ScopeProtectionEngine.validateTarget("https://portal.example.com/apiv2", program) is ScopeVerdict.Blocked)
        assertTrue(ScopeProtectionEngine.validateTarget("http://portal.example.com/api/v1", program) is ScopeVerdict.Blocked)

        assertTrue(ScopeProtectionEngine.validateTarget("192.0.2.42", program) is ScopeVerdict.Allowed)
        assertTrue(ScopeProtectionEngine.validateTarget("192.0.3.42", program) is ScopeVerdict.Blocked)
        assertTrue(ScopeProtectionEngine.validateTarget("198.51.100.10", program) is ScopeVerdict.Allowed)
        assertTrue(ScopeProtectionEngine.validateTarget("198.51.100.11", program) is ScopeVerdict.Blocked)
    }

    @Test
    fun missingProgramEmptyScopeAndPolicyRecheckBlockTesting() {
        val noProgram = ScopeProtectionEngine.validateTarget("api.example.com", null)
        assertEquals("no_program", (noProgram as ScopeVerdict.Blocked).code)

        val emptyScope = sampleProgram(inScope = emptyList())
        val emptyVerdict = ScopeProtectionEngine.validateTarget("api.example.com", emptyScope)
        assertEquals("unclear_scope", (emptyVerdict as ScopeVerdict.Blocked).code)

        val stale = sampleProgram(needsRecheck = true)
        val staleVerdict = ScopeProtectionEngine.validateTarget("api.example.com", stale)
        assertEquals("policy_recheck_required", (staleVerdict as ScopeVerdict.Blocked).code)
    }

    @Test
    fun discoveredRedirectsAndSubdomainsAreNotAutoTrusted() {
        val program = sampleProgram()
        val redirect = ScopeProtectionEngine.validateDiscoveredAsset("https://sso.thirdparty.net/login", program, "HTTP redirect")
        assertTrue(redirect is ScopeVerdict.Blocked)
        assertTrue((redirect as ScopeVerdict.Blocked).reason.contains("never automatically treated as in-scope"))

        val allowedSub = ScopeProtectionEngine.validateDiscoveredAsset("dev.example.com", program, "Subdomain enum")
        assertTrue(allowedSub is ScopeVerdict.Allowed)
    }

    @Test
    fun rateLimiterEnforcesMinDelayAndPerMinuteWindow() {
        var now = 1_000L
        val tracker = RateLimitTracker { now }
        val program = sampleProgram(rateLimitPerMinute = 2, minDelayMs = 500L)

        // First request succeeds.
        assertEquals(null, tracker.checkAndAcquire(program))

        // Too soon -> blocked by minDelay.
        now = 1_200L
        val delayBlock = tracker.checkAndAcquire(program)
        assertTrue(delayBlock is ScopeVerdict.Blocked)
        assertEquals("rate_limit_delay", (delayBlock as ScopeVerdict.Blocked).code)

        // After delay -> second request succeeds.
        now = 1_600L
        assertEquals(null, tracker.checkAndAcquire(program))

        // Within 60s window at limit=2 -> blocked by rate_limit_exceeded.
        now = 2_500L
        val windowBlock = tracker.checkAndAcquire(program)
        assertTrue(windowBlock is ScopeVerdict.Blocked)
        assertEquals("rate_limit_exceeded", (windowBlock as ScopeVerdict.Blocked).code)

        // After 60s window rolls past first timestamp -> allowed again.
        now = 61_500L
        assertEquals(null, tracker.checkAndAcquire(program))
    }

    @Test
    fun commandValidationBlocksDangerousToolsFlagsShellChainingAndOutOfScope() {
        val program = sampleProgram()
        val blockedCommands = listOf(
            "sqlmap -u https://api.example.com" to "blocked_tool",
            "hydra -l admin https://api.example.com" to "blocked_tool",
            "rm -rf /tmp/test" to "blocked_tool",
            "sudo whois api.example.com" to "blocked_tool",
            "python3 recon.py api.example.com" to "blocked_tool",
            "bash -c whois api.example.com" to "blocked_tool",
            "dig api.example.com; whois api.example.com" to "shell_chaining_blocked",
            "dig api.example.com && curl https://api.example.com" to "shell_chaining_blocked",
            "curl https://$(cat x).example.com" to "shell_chaining_blocked",
            "dig api.example.com > out.txt" to "shell_chaining_blocked",
            "curl -X DELETE https://api.example.com/item" to "destructive_http_blocked",
            "curl -XDELETE https://api.example.com/item" to "destructive_http_blocked",
            "curl --data foo=bar https://api.example.com/submit" to "destructive_http_blocked",
            "nmap -sU api.example.com" to "unsafe_nmap_flags",
            "nmap -A api.example.com" to "unsafe_nmap_flags",
            "nmap -O api.example.com" to "unsafe_nmap_flags",
            "nmap --script=vuln api.example.com" to "unsafe_nmap_flags",
            "nmap -T5 api.example.com" to "unsafe_nmap_flags",
            "dig admin.example.com" to "out_of_scope",
            "curl -I https://evil.org" to "not_in_scope",
        )
        for ((cmd, expectedCode) in blockedCommands) {
            val verdict = ScopeProtectionEngine.validateCommand(cmd, program)
            assertTrue("Expected Blocked for '$cmd' but got $verdict", verdict is ScopeVerdict.Blocked)
            assertEquals("Wrong code for '$cmd'", expectedCode, (verdict as ScopeVerdict.Blocked).code)
        }
    }

    @Test
    fun safeInScopeCommandsRequireConfirmation() {
        val program = sampleProgram()
        val safeCommands = listOf(
            "dig +noall +answer A AAAA MX TXT CNAME api.example.com",
            "curl -sS -I --max-time 10 --max-redirs 0 https://api.example.com",
            "openssl s_client -connect api.example.com:443 -servername api.example.com -brief",
            "nmap -sV -Pn --top-ports 100 -T2 api.example.com",
            "subfinder -d api.example.com -silent -rl 1",
        )
        for (cmd in safeCommands) {
            val verdict = ScopeProtectionEngine.validateCommand(cmd, program)
            assertTrue("Expected NeedsConfirmation for '$cmd' but got $verdict", verdict is ScopeVerdict.NeedsConfirmation)
        }
    }

    @Test
    fun secretRedactorMasksHeadersAndInlineTokens() {
        val raw = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig
            Cookie: session_id=abc123xyz; theme=dark
            Set-Cookie: sid=supersecret999; HttpOnly; Secure
            X-API-Key: sk_live_1234567890
            password=myRealPassword!
        """.trimIndent()
        val redacted = SecretRedactor.redact(raw)
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(redacted.contains("abc123xyz"))
        assertFalse(redacted.contains("supersecret999"))
        assertFalse(redacted.contains("sk_live_1234567890"))
        assertFalse(redacted.contains("myRealPassword"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun internalLoopbackMetadataAndPrivateAddressesAreAlwaysBlocked() {
        val permissiveProgram = sampleProgram(
            inScope = listOf(
                ScopeRule("*.localhost", ScopeAssetType.Wildcard),
                ScopeRule("127.0.0.0/8", ScopeAssetType.Cidr),
                ScopeRule("169.254.0.0/16", ScopeAssetType.Cidr),
                ScopeRule("10.0.0.0/8", ScopeAssetType.Cidr),
                ScopeRule("192.168.1.0/24", ScopeAssetType.Cidr),
            ),
            outOfScope = emptyList(),
        )
        val blockedTargets = listOf(
            "localhost",
            "admin.localhost",
            "http://127.0.0.1:8080/status",
            "http://169.254.169.254/latest/meta-data/",
            "10.0.0.5",
            "192.168.1.10",
            "0.0.0.0",
        )
        for (target in blockedTargets) {
            val verdict = ScopeProtectionEngine.validateTarget(target, permissiveProgram)
            assertTrue("Expected internal block for $target, got $verdict", verdict is ScopeVerdict.Blocked)
            assertEquals("internal_target_blocked", (verdict as ScopeVerdict.Blocked).code)
        }
        assertTrue(ScopeProtectionEngine.isRestrictedAddress(java.net.InetAddress.getByName("127.0.0.1")))
        assertTrue(ScopeProtectionEngine.isRestrictedAddress(java.net.InetAddress.getByName("169.254.169.254")))
        assertFalse(ScopeProtectionEngine.isRestrictedAddress(java.net.InetAddress.getByName("93.184.216.34")))
    }

    @Test
    fun hardenedCommandValidationBlocksBypassFlagsSchemesAndEscapes() {
        val program = sampleProgram()
        val bypassAttempts = listOf(
            "curl -s https://api.example.com\nwhois evil.org" to "shell_chaining_blocked",
            "curl -s https://api.example.com < /etc/passwd" to "shell_chaining_blocked",
            "curl -s file:///etc/passwd" to "unsafe_scheme_blocked",
            "curl -K /sdcard/evil.cfg https://api.example.com" to "destructive_http_blocked",
            "curl -o /sdcard/out.txt https://api.example.com" to "destructive_http_blocked",
            "curl -x http://127.0.0.1:8080 https://api.example.com" to "destructive_http_blocked",
            "curl @/data/local/tmp/secret https://api.example.com" to "destructive_http_blocked",
            "curl -I --url=https://evil.org" to "not_in_scope",
            "nmap -iL /tmp/targets.txt api.example.com" to "unsafe_nmap_flags",
            "nmap --script=default api.example.com" to "unsafe_nmap_flags",
            "openssl s_client -connect api.example.com:443 -CAfile /tmp/ca.pem" to "unsafe_tool_flag",
            "subfinder -d api.example.com -o /sdcard/subs.txt" to "unsafe_tool_flag",
        )
        for ((cmd, expectedCode) in bypassAttempts) {
            val verdict = ScopeProtectionEngine.validateCommand(cmd, program)
            assertTrue("Expected Blocked for '$cmd' but got $verdict", verdict is ScopeVerdict.Blocked)
            assertEquals("Wrong code for '$cmd'", expectedCode, (verdict as ScopeVerdict.Blocked).code)
        }
    }
}
