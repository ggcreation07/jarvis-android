package app.shilex.android.bugbounty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxReconPlannerTest {
    private fun acmeProgram(needsRecheck: Boolean = false) = BugBountyProgram(
        id = "acme-1",
        name = "Acme",
        policy = ProgramPolicy(
            inScope = listOf(ScopeRule("*.acme.example", ScopeAssetType.Wildcard)),
            outOfScope = listOf(ScopeRule("admin.acme.example", ScopeAssetType.Domain)),
            rateLimitPerMinute = 20,
            minDelayMs = 500L,
            needsRecheck = needsRecheck,
        ),
    )

    @Test
    fun parseDiscoveryOutputResolvesAbsoluteAndGoBinPaths() {
        val raw = """
            JARVIS_PONG
            JARVIS_OK:dig:/data/data/com.termux/files/usr/bin/dig
            JARVIS_OK:curl:/data/data/com.termux/files/usr/bin/curl
            JARVIS_OK:subfinder:/data/data/com.termux/files/home/go/bin/subfinder
            JARVIS_OK:unknown_tool:/data/data/com.termux/files/usr/bin/unknown_tool
        """.trimIndent()
        val parsed = TermuxBridge.parseDiscoveryOutput(raw)
        assertEquals("/data/data/com.termux/files/usr/bin/dig", parsed["dig"])
        assertEquals("/data/data/com.termux/files/usr/bin/curl", parsed["curl"])
        assertEquals("/data/data/com.termux/files/home/go/bin/subfinder", parsed["subfinder"])
        assertFalse(parsed.containsKey("unknown_tool"))
        assertFalse(parsed.containsKey("nmap"))
    }

    @Test
    fun onCommandResultTracksConnectedAndPluginErrorsWithRedaction() {
        TermuxBridge.clearExecutionLog()
        val okRes = TermuxExecutionResult(
            requestId = 9001,
            command = "curl -I https://api.acme.example",
            stdout = "HTTP/2 200\nAuthorization: Bearer SECRET_TOKEN_123",
            stderr = "",
            exitCode = 0,
        )
        TermuxBridge.onCommandResult(9001, okRes.command, okRes)
        assertTrue(TermuxBridge.connectionState.value is TermuxConnectionState.Connected)
        val logged = TermuxBridge.executionLog.value.first()
        assertFalse(logged.stdout.contains("SECRET_TOKEN_123"))
        assertTrue(logged.stdout.contains("[REDACTED]"))

        val pluginErr = TermuxExecutionResult(
            requestId = 9002,
            command = "dig api.acme.example",
            stdout = "",
            stderr = "",
            exitCode = -1,
            pluginErrCode = 1,
            pluginErrMessage = "RUN_COMMAND rejected: allow-external-apps property is not set to true",
        )
        TermuxBridge.onCommandResult(9002, pluginErr.command, pluginErr)
        val state = TermuxBridge.connectionState.value
        assertTrue(state is TermuxConnectionState.Error)
        assertTrue((state as TermuxConnectionState.Error).setupHint.contains("allow-external-apps"))
    }

    @Test
    fun plannerChainsDnsToHeadersToTlsBasedOnRealOutput() {
        val program = acmeProgram()
        val tools = setOf("dig", "curl", "openssl", "whois")

        val step1 = TermuxReconPlanner.initialStep("app.acme.example", program, tools)
        assertNotNull(step1)
        assertEquals("dns", step1!!.kind)

        val dnsResult = TermuxExecutionResult(
            requestId = 1,
            command = step1.command,
            stdout = "app.acme.example. 300 IN A 93.184.216.34",
            stderr = "",
            exitCode = 0,
        )
        val step2 = TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(step1 to dnsResult), tools)
        assertNotNull(step2)
        assertEquals("headers", step2!!.kind)

        val headersResult = TermuxExecutionResult(
            requestId = 2,
            command = step2.command,
            stdout = "HTTP/1.1 200 OK\nServer: nginx",
            stderr = "",
            exitCode = 0,
        )
        val step3 = TermuxReconPlanner.chooseNextStep(
            "app.acme.example",
            program,
            listOf(step1 to dnsResult, step2 to headersResult),
            tools,
        )
        assertNotNull(step3)
        assertEquals("tls", step3!!.kind)
    }

    @Test
    fun plannerNeverFollowsOutOfScopeRedirectOrOutOfScopeSubdomain() {
        val program = acmeProgram()
        val subStep = NextReconStep("subdomains", "app.acme.example", "subfinder -d app.acme.example -silent -rl 1", "enum")
        val subOut = TermuxExecutionResult(
            requestId = 10,
            command = subStep.command,
            stdout = "admin.acme.example\nevil.other.net\napi.acme.example\n",
            stderr = "",
            exitCode = 0,
        )
        val next = TermuxReconPlanner.chooseNextStep(
            "app.acme.example",
            program,
            listOf(subStep to subOut),
            installedTools = setOf("subfinder", "httpx"),
        )
        assertNotNull(next)
        assertEquals("tech", next!!.kind)
        assertEquals("api.acme.example", next.target)

        // Redirect outside scope must NEVER produce a step targeting the external host.
        val hdrStep = NextReconStep("headers", "app.acme.example", "curl -sS -I --max-time 10 --max-redirs 0 https://app.acme.example", "hdr")
        val hdrOut = TermuxExecutionResult(
            requestId = 11,
            command = hdrStep.command,
            stdout = "HTTP/1.1 302 Found\nLocation: https://sso.thirdparty.net/login",
            stderr = "",
            exitCode = 0,
        )
        val afterRedirect = TermuxReconPlanner.chooseNextStep(
            "app.acme.example",
            program,
            listOf(hdrStep to hdrOut),
            installedTools = setOf("curl", "whois"),
        )
        assertNotNull(afterRedirect)
        assertEquals("app.acme.example", afterRedirect!!.target)
        assertFalse(afterRedirect.command.contains("thirdparty.net"))
    }

    @Test
    fun plannerStopsOnPluginFailureTimeoutRecheckAndMaxSteps() {
        val program = acmeProgram()
        val step = NextReconStep("dns", "app.acme.example", "dig app.acme.example", "dns")

        val pluginFail = TermuxExecutionResult(1, step.command, "", "", -1, pluginErrCode = 1, pluginErrMessage = "denied")
        assertNull(TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(step to pluginFail), setOf("dig", "curl")))

        val timeout = TermuxExecutionResult(2, step.command, "", "", -1, timedOut = true)
        assertNull(TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(step to timeout), setOf("dig", "curl")))

        val ok = TermuxExecutionResult(3, step.command, "app.acme.example. 60 IN A 1.2.3.4", "", 0)
        assertNull(TermuxReconPlanner.chooseNextStep("app.acme.example", acmeProgram(needsRecheck = true), listOf(step to ok), setOf("dig", "curl")))
        assertNull(TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(step to ok), setOf("dig", "curl"), maxSteps = 1))
    }

    @Test
    fun plannerIncludesNmapOnlyWhenExplicitlyAllowedAndInstalled() {
        val program = acmeProgram()
        val whoisStep = NextReconStep("whois", "app.acme.example", "whois app.acme.example", "w")
        val ok = TermuxExecutionResult(1, whoisStep.command, "Domain: acme.example", "", 0)

        assertNull(
            TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(whoisStep to ok), setOf("whois", "nmap"), allowPortScan = false),
        )
        val withPorts = TermuxReconPlanner.chooseNextStep("app.acme.example", program, listOf(whoisStep to ok), setOf("whois", "nmap"), allowPortScan = true)
        assertNotNull(withPorts)
        assertEquals("ports", withPorts!!.kind)
        assertTrue(withPorts.command.contains("-T2"))
    }
}
