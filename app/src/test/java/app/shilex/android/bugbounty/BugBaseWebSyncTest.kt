package app.shilex.android.bugbounty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BugBaseWebSyncTest {
    @Test
    fun normalizeAndValidateUrlAllowsHttpsAndBlocksUnsafeOrInternalUrls() {
        val ok = BugBaseWebSync.normalizeAndValidateUrl("bugbase.ai/programs/acme")
        assertTrue(ok.isSuccess)
        assertEquals("https://bugbase.ai/programs/acme", ok.getOrNull())

        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("http://bugbase.ai").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("javascript:alert(1)").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("file:///etc/passwd").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("https://127.0.0.1/admin").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("https://localhost:8080").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("https://169.254.169.254/latest/meta-data/").isFailure)
        assertTrue(BugBaseWebSync.normalizeAndValidateUrl("https://user:pass@bugbase.ai/").isFailure)
    }

    @Test
    fun htmlToReadableTextStripsScriptsRedactsSecretsAndParsesBugBaseHeadings() {
        val html = """
            <html>
              <head>
                <title>NovaPay Security | BugBase</title>
                <script>window.__SECRET="sk_live_12345678901234567890";</script>
                <style>body { color: #fff; }</style>
              </head>
              <body>
                <h1>NovaPay Security</h1>
                <h2>In-Scope Assets</h2>
                <ul>
                  <li>1. *.novapay.example</li>
                  <li>2. https://api.novapay.example/v2</li>
                </ul>
                <h2>Out-of-Scope Assets</h2>
                <p>blog.novapay.example</p>
                <h2>Program Rules</h2>
                <p>Rate limit: 15 req/min. Authorization: Bearer SHOULD_NOT_LEAK_TOKEN</p>
                <h2>Bounty Rewards</h2>
                <p>$200 &amp; up to $5000</p>
              </body>
            </html>
        """.trimIndent()

        val title = BugBaseWebSync.extractHtmlTitle(html)
        assertEquals("NovaPay Security", title)

        val readable = BugBaseWebSync.htmlToReadableText(html)
        assertFalse(readable.contains("window.__SECRET"))
        assertFalse(readable.contains("SHOULD_NOT_LEAK_TOKEN"))
        assertTrue(readable.contains("$200 & up to $5000"))

        val (name, policy) = BugBasePolicyParser.parse(readable, fallbackName = title, programUrl = "https://bugbase.ai/programs/novapay")
        assertEquals("NovaPay Security", name)
        assertTrue(policy.inScope.any { it.pattern == "*.novapay.example" })
        assertTrue(policy.inScope.any { it.pattern == "https://api.novapay.example/v2" })
        assertTrue(policy.outOfScope.any { it.pattern == "blog.novapay.example" })
        assertEquals(15, policy.rateLimitPerMinute)
        assertTrue(policy.rewardInfo.contains("$5000"))
    }

    @Test
    fun parseBrowserExtractionJsonUnwrapsChromiumStringAndValidatesHttps() {
        val chromiumQuoted = "\"{\\\"title\\\":\\\"Acme Corp | BugBase\\\",\\\"url\\\":\\\"https://bugbase.ai/programs/acme\\\",\\\"text\\\":\\\"In-Scope Assets\\\\n*.acme.example\\\\nAuthorization: Bearer SECRET_XYZ\\\"}\""
        val extracted = BugBaseWebSync.parseBrowserExtractionJson(chromiumQuoted).getOrThrow()
        assertEquals("Acme Corp", extracted.title)
        assertEquals("https://bugbase.ai/programs/acme", extracted.url)
        assertTrue(extracted.visibleText.contains("*.acme.example"))
        assertFalse(extracted.visibleText.contains("SECRET_XYZ"))

        val unsafe = "{\"title\":\"Bad\",\"url\":\"http://bugbase.ai/login\",\"text\":\"hello world text\"}"
        assertTrue(BugBaseWebSync.parseBrowserExtractionJson(unsafe).isFailure)
    }
}
