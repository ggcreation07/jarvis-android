package app.shilex.android.tools

import app.shilex.android.Branding
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperSocialProfilesTest {

    @Test
    fun templatesContainPlaceholderAndNeverHardcodeDeveloperHandle() {
        assertTrue(DeveloperSocialProfiles.platforms.size >= 10)
        DeveloperSocialProfiles.platforms.forEach { spec ->
            assertTrue("${spec.key} template must use {handle}", "{handle}" in spec.urlTemplate)
            assertFalse("${spec.key} template must NOT hardcode handle", Branding.DEVELOPER_HANDLE in spec.urlTemplate)
            assertFalse("${spec.key} template must NOT hardcode secondary handle", Branding.INSTAGRAM_SECOND_HANDLE in spec.urlTemplate)
        }
    }

    @Test
    fun dynamicallyInsertsDeveloperHandleForAnyPlatform() {
        val ig = DeveloperSocialProfiles.resolvePlatform("instagram")!!
        assertEquals("https://www.instagram.com/${Branding.DEVELOPER_HANDLE}/", ig.buildUrl())
        assertEquals("https://www.instagram.com/${Branding.INSTAGRAM_SECOND_HANDLE}/", ig.buildUrl(Branding.INSTAGRAM_SECOND_HANDLE))

        val yt = DeveloperSocialProfiles.resolvePlatform("yt")!!
        assertEquals("https://www.youtube.com/@${Branding.DEVELOPER_HANDLE}", yt.buildUrl())

        val gh = DeveloperSocialProfiles.resolvePlatform("github")!!
        assertEquals("https://github.com/${Branding.DEVELOPER_HANDLE}", gh.buildUrl())

        val x = DeveloperSocialProfiles.resolvePlatform("twitter")!!
        assertEquals("https://x.com/${Branding.DEVELOPER_HANDLE}", x.buildUrl())

        val fb = DeveloperSocialProfiles.resolvePlatform("facebook")!!
        assertEquals("https://www.facebook.com/${Branding.DEVELOPER_HANDLE}", fb.buildUrl())

        // Unlisted single-word platform dynamically synthesizes default template.
        val vimeo = DeveloperSocialProfiles.resolvePlatform("vimeo")
        assertNotNull(vimeo)
        assertEquals("https://vimeo.com/${Branding.DEVELOPER_HANDLE}", vimeo!!.buildUrl())
    }

    @Test
    fun notFoundMessageSuggestsOtherPlatformsAndContainsZeroUrls() {
        val gh = DeveloperSocialProfiles.resolvePlatform("github")!!
        val alts = DeveloperSocialProfiles.suggestAlternatives("github")
        assertTrue(alts.isNotEmpty())
        assertFalse("GitHub" in alts)
        val msg = DeveloperSocialProfiles.notFoundMessage(gh)
        assertFalse("Message must never contain http:// or https://", "http" in msg.lowercase())
        assertFalse("Message must never contain .com", ".com" in msg.lowercase())
        assertTrue("Message should mention at least one alternative platform", alts.any { it in msg })
    }

    @Test
    fun checkProfileExistsHandles404MissingMarkerFoundAndLoginWallConservatively() {
        val spec = DeveloperSocialProfiles.resolvePlatform("github")!!

        val http404 = fakeHttp(404, "Not Found")
        assertEquals(ProfileStatus.NotFound, DeveloperSocialProfiles.checkProfileExists(http404, spec))

        val httpMissingText = fakeHttp(200, "<html>Sorry, this page isn't available.</html>")
        assertEquals(ProfileStatus.NotFound, DeveloperSocialProfiles.checkProfileExists(httpMissingText, spec))

        val httpFound = fakeHttp(200, "<html><title>${Branding.DEVELOPER_HANDLE} profile</title></html>")
        assertEquals(ProfileStatus.Found, DeveloperSocialProfiles.checkProfileExists(httpFound, spec))

        val httpLoginWall = fakeHttp(200, "<html>Sign in to continue</html>")
        assertEquals(ProfileStatus.Unknown, DeveloperSocialProfiles.checkProfileExists(httpLoginWall, spec))
    }

    private fun fakeHttp(code: Int, body: String): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 404) "Not Found" else "OK")
                        .body(body.toResponseBody("text/html".toMediaType()))
                        .build()
                },
            )
            .build()
}
