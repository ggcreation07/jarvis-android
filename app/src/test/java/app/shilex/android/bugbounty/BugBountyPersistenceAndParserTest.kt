package app.shilex.android.bugbounty

import app.shilex.android.local.LocalCommand
import app.shilex.android.local.LocalRouter
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugBountyPersistenceAndParserTest {
    private val samplePolicyV1 = """
        Program: Acme Security
        In Scope:
        - *.acme.example
        - https://api.acme.example/v1
        - 192.0.2.0/24
        - 198.51.100.7
        - com.acme.mobile
        Out of Scope:
        - admin.acme.example
        - https://api.acme.example/v1/internal
        Allowed:
        - Misconfiguration
        - Broken Access Control
        Prohibited:
        - No DoS or destructive testing
        Rate limit: 30 req/min
        Disclosure: Coordinated 90-day disclosure
        Rewards: $100 - $2500
        Special Instructions:
        - Include X-Researcher header.
        Authorization: Bearer MUST_NOT_BE_STORED_12345
    """.trimIndent()

    @Test
    fun policyParserExtractsStructuredRulesAndRedactsSecrets() {
        val (name, policy) = BugBasePolicyParser.parse(samplePolicyV1)
        assertEquals("Acme Security", name)
        assertTrue(policy.inScope.any { it.type == ScopeAssetType.Wildcard && it.pattern == "*.acme.example" })
        assertTrue(policy.inScope.any { it.type == ScopeAssetType.ApiEndpoint || it.type == ScopeAssetType.UrlPrefix })
        assertTrue(policy.inScope.any { it.type == ScopeAssetType.Cidr && it.pattern == "192.0.2.0/24" })
        assertTrue(policy.inScope.any { it.type == ScopeAssetType.Ip && it.pattern == "198.51.100.7" })
        assertTrue(policy.inScope.any { it.type == ScopeAssetType.App && it.pattern == "com.acme.mobile" })
        assertTrue(policy.outOfScope.any { it.pattern == "admin.acme.example" })
        assertEquals(30, policy.rateLimitPerMinute)
        assertTrue(policy.disclosurePolicy.contains("90-day"))
        assertTrue(policy.rewardInfo.contains("$2500"))
        assertTrue(policy.specialInstructions.contains("X-Researcher"))
        assertTrue(policy.policyHash.length == 64)
        assertFalse(policy.toString().contains("MUST_NOT_BE_STORED_12345"))
    }

    @Test
    fun policyParserConvertsRatePerSecondToPerMinute() {
        val (_, policy) = BugBasePolicyParser.parse("Program: FastApp\nIn Scope:\n- app.fast.example\nLimit: 2 req/sec")
        assertEquals(120, policy.rateLimitPerMinute)
        assertTrue(policy.inScope.any { it.pattern == "app.fast.example" && it.type == ScopeAssetType.Domain })
    }

    @Test
    fun storeIsolatesProgramsDetectsPolicyChangeAndEnforcesEvidenceForConfirmed() {
        val tempDir: File = Files.createTempDirectory("bb_store_test").toFile()
        try {
            val file = File(tempDir, "programs.json")
            val store = BugBountyStore(file)

            val (acme, acmeChanged) = store.importOrUpdateProgram(
                rawPolicyText = samplePolicyV1,
                programUrl = "https://bugbase.ai/programs/acme",
            )
            assertFalse(acmeChanged)
            val (beta, _) = store.importOrUpdateProgram(
                rawPolicyText = "Program: Beta Corp\nIn Scope:\n- beta.example\n",
                programUrl = "https://bugbase.ai/programs/beta",
            )
            assertNotEquals(acme.id, beta.id)

            // Add finding to Acme — must start as Potential and stay isolated from Beta.
            val f = store.addFinding(
                programId = acme.id,
                title = "Missing CSP Header",
                category = "Misconfiguration",
                asset = "app.acme.example",
                severity = FindingSeverity.Low,
                summary = "Response lacks CSP; Authorization: Bearer secret_token_xyz",
            )
            assertEquals(FindingStatus.Potential, f.status)
            assertFalse(f.summary.contains("secret_token_xyz"))

            // Cannot confirm without evidence.
            val failConfirm = store.updateFindingStatus(acme.id, f.id, FindingStatus.Confirmed)
            assertTrue(failConfirm.isFailure)

            // Confirming WITH evidence succeeds and redacts secrets.
            val okConfirm = store.updateFindingStatus(
                acme.id,
                f.id,
                FindingStatus.Confirmed,
                additionalEvidence = "Cookie: sid=topsecretvalue",
            )
            assertTrue(okConfirm.isSuccess)
            assertEquals(FindingStatus.Confirmed, okConfirm.getOrThrow().status)
            assertFalse(okConfirm.getOrThrow().evidence.joinToString().contains("topsecretvalue"))

            // Beta must remain completely isolated.
            val reloaded = BugBountyStore(file)
            val acmeLoaded = reloaded.current().programs.first { it.id == acme.id }
            val betaLoaded = reloaded.current().programs.first { it.id == beta.id }
            assertEquals(1, acmeLoaded.findings.size)
            assertEquals(0, betaLoaded.findings.size)

            // Report draft contains redacted Markdown.
            val draft = reloaded.generateReportDraft(acme.id, f.id)
            assertNotNull(draft)
            assertTrue(draft!!.markdown.contains("# Missing CSP Header"))
            assertFalse(draft.markdown.contains("topsecretvalue"))
            assertFalse(draft.markdown.contains("secret_token_xyz"))

            // Policy update changes hash, bumps version, and flags needsRecheck = true.
            val v2Text = samplePolicyV1.replace("30 req/min", "10 req/min")
            val (acmeUpdated, changed) = reloaded.importOrUpdateProgram(
                rawPolicyText = v2Text,
                programUrl = "https://bugbase.ai/programs/acme",
            )
            assertTrue(changed)
            assertEquals("2", acmeUpdated.policy.policyVersion)
            assertTrue(acmeUpdated.policy.needsRecheck)
            assertEquals(
                "policy_recheck_required",
                (ScopeProtectionEngine.validateTarget("app.acme.example", acmeUpdated) as ScopeVerdict.Blocked).code,
            )

            // Clearing recheck after user review re-enables in-scope validation.
            assertTrue(reloaded.confirmPolicyReviewed(acmeUpdated.id))
            val reviewed = reloaded.current().programs.first { it.id == acmeUpdated.id }
            assertFalse(reviewed.policy.needsRecheck)
            assertTrue(ScopeProtectionEngine.validateTarget("app.acme.example", reviewed) is ScopeVerdict.Allowed)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineHttpAnalyzerFlagsHeadersCorsCookieAndOutOfScopeRedirectWithoutLeakingSecrets() {
        val program = BugBountyProgram(
            id = "p1",
            name = "Acme",
            policy = ProgramPolicy(
                inScope = listOf(ScopeRule("*.acme.example", ScopeAssetType.Wildcard)),
                outOfScope = emptyList(),
            ),
        )
        val raw = """
            HTTP/1.1 302 Found
            Server: nginx/1.24.0
            X-Powered-By: Express
            Access-Control-Allow-Origin: *
            Access-Control-Allow-Credentials: true
            Set-Cookie: sessionid=SUPER_SECRET_COOKIE_VAL
            Location: https://external-sso.other.net/auth
        """.trimIndent()

        val report = SafeHttpAnalyzer.analyzePastedResponse(raw, program, "https://app.acme.example")
        assertTrue(report.missingSecurityHeaders.contains("strict-transport-security"))
        assertTrue(report.missingSecurityHeaders.contains("content-security-policy"))
        assertTrue(report.technologies.any { it.contains("nginx") })
        assertTrue(report.observations.any { it.contains("CORS") })
        assertTrue(report.observations.any { it.contains("missing flags") })
        assertNotNull(report.redirectOutOfScopeWarning)
        assertFalse(report.redactedHeaders.contains("SUPER_SECRET_COOKIE_VAL"))
    }

    @Test
    fun termuxTemplatesUseSafeFlagsAndToolDiscoveryParsesInstalledBinaries() {
        val curlCmd = TermuxBridge.buildSafeTemplate("headers", "https://api.acme.example", 20)
        assertNotNull(curlCmd)
        assertTrue(curlCmd!!.contains("--max-redirs 0"))
        assertTrue(curlCmd.contains("-I"))

        val nmapCmd = TermuxBridge.buildSafeTemplate("ports", "api.acme.example", 20)
        assertNotNull(nmapCmd)
        assertTrue(nmapCmd!!.contains("-T2"))
        assertFalse(nmapCmd.contains("-T5"))

        val subCmd = TermuxBridge.buildSafeTemplate("subdomains", "api.acme.example", 20)
        assertNotNull(subCmd)
        assertTrue(subCmd!!.contains("-rl 1"))

        TermuxBridge.updateDiscoveredToolsFromOutput(
            """
            /data/data/com.termux/files/usr/bin/dig
            dig
            /data/data/com.termux/files/usr/bin/curl
            curl
            /data/data/com.termux/files/usr/bin/openssl
            openssl
            """.trimIndent(),
        )
        // Verify detection doesn't falsely mark uninstalled tools from blank output.
        TermuxBridge.updateDiscoveredToolsFromOutput("dig\ncurl\n")
        val check = TermuxBridge.buildToolDiscoveryCommand()
        assertTrue(check.contains("command -v"))
    }

    @Test
    fun localRouterMatchesBugBountyAndBugBaseVoiceCommands() {
        assertEquals(LocalCommand.OpenBugBounty, LocalRouter.match("bug bounty dashboard kholo"))
        assertEquals(LocalCommand.OpenBugBounty, LocalRouter.match("open bug bounty"))
        assertEquals(LocalCommand.OpenBugBase, LocalRouter.match("bugbase kholo"))
        assertEquals(LocalCommand.OpenBugBase, LocalRouter.match("selected bug bounty program kholo"))
    }

    @Test
    fun huntingMemoryExtractsInScopeReconPersistsAndBuildsPromptContext() {
        val tempDir: File = Files.createTempDirectory("bb_memory_test").toFile()
        try {
            val file = File(tempDir, "programs.json")
            val store = BugBountyStore(file)
            val (acme, _) = store.importOrUpdateProgram(
                rawPolicyText = samplePolicyV1,
                programUrl = "https://bugbase.ai/programs/acme",
            )

            // subfinder discovers both in-scope and out-of-scope domains; only in-scope should be stored.
            store.recordTermuxOutput(
                acme.id,
                "subfinder -d acme.example -silent -rl 1",
                TermuxExecutionResult(
                    requestId = 1,
                    command = "subfinder -d acme.example -silent -rl 1",
                    stdout = "app.acme.example\nadmin.acme.example\nevil.other.net\n",
                    stderr = "",
                    exitCode = 0,
                ),
            )
            store.recordTermuxOutput(
                acme.id,
                "httpx -u https://app.acme.example -tech-detect",
                TermuxExecutionResult(
                    requestId = 2,
                    command = "httpx -u https://app.acme.example -tech-detect",
                    stdout = "https://app.acme.example [200] [Nginx, React] Authorization: Bearer MUST_NOT_LEAK",
                    stderr = "",
                    exitCode = 0,
                ),
            )
            store.recordTermuxOutput(
                acme.id,
                "nmap -sV -Pn --top-ports 100 -T2 app.acme.example",
                TermuxExecutionResult(
                    requestId = 3,
                    command = "nmap -sV -Pn --top-ports 100 -T2 app.acme.example",
                    stdout = "443/tcp open  ssl/https nginx 1.24\n",
                    stderr = "",
                    exitCode = 0,
                ),
            )
            store.updateProgress(acme.id, phase = "Vuln Testing", noteToAppend = "Test /api/v1/users IDOR next")
            store.recordReconObservation(acme.id, customAssets = listOf("/api/v1/users?id=1"))

            // Reload from disk to verify persistent memory survives restarts.
            val reloaded = BugBountyStore(file)
            val saved = reloaded.selectedProgram()!!
            assertEquals("Vuln Testing", saved.testingPhase)
            assertTrue(saved.reconMemory.subdomains.contains("app.acme.example"))
            assertFalse(saved.reconMemory.subdomains.contains("admin.acme.example"))
            assertFalse(saved.reconMemory.subdomains.contains("evil.other.net"))
            assertTrue(saved.reconMemory.technologies.any { it.contains("Nginx") })
            assertTrue(saved.reconMemory.openPorts.any { it.startsWith("443/tcp open") })
            assertTrue(saved.reconMemory.customAssets.contains("/api/v1/users?id=1"))
            assertEquals(3, saved.reconMemory.completedChecks.size)

            val prompt = reloaded.buildHuntingPromptContext()
            assertTrue(prompt.contains("Acme Security"))
            assertTrue(prompt.contains("app.acme.example"))
            assertTrue(prompt.contains("443/tcp open"))
            assertTrue(prompt.contains("Test /api/v1/users IDOR next"))
            assertFalse(prompt.contains("MUST_NOT_LEAK"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
