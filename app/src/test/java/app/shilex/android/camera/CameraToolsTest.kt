package app.shilex.android.camera

import app.shilex.android.task.Capabilities
import app.shilex.android.tools.CameraTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraToolsTest {
    @Test
    fun backCameraSelectedForSurroundingAndFrontInHinglishQueries() {
        val backQueries = listOf(
            "dekho mere samne kya he",
            "mere saamne kya rakha hai",
            "Jarvis ye kya hai batao",
            "what's in front of me",
            "read this bottle label",
            "back camera se dekho",
        )
        backQueries.forEach { query ->
            // Even if an LLM gets confused by Hindi "samne" and requests "front", query intent stays Back!
            assertEquals(
                "Expected Back camera for query '$query'",
                CameraLens.Back,
                CameraLensRouter.inferLens("front", query),
            )
            assertEquals(
                CameraLens.Back,
                CameraLensRouter.inferLens(null, query),
            )
        }
    }

    @Test
    fun frontCameraSelectedForSelfAppearanceAndFrontCamQueries() {
        val frontQueries = listOf(
            "me kaisa dikh raha hu",
            "main kaisi lag rahi hoon",
            "how do I look right now",
            "mera chehra aur baal kaise lag rahe hain",
            "check my outfit",
            "front camera open karo aur dekho",
            "selfie camera se dekho",
        )
        frontQueries.forEach { query ->
            assertEquals(
                "Expected Front camera for query '$query'",
                CameraLens.Front,
                CameraLensRouter.inferLens(null, query),
            )
            assertEquals(
                CameraLens.Front,
                CameraLensRouter.inferLens("back", query),
            )
        }
    }

    @Test
    fun fallsBackToToolLensWhenQueryIsGeneric() {
        assertEquals(CameraLens.Front, CameraLensRouter.inferLens("front", "check this please"))
        assertEquals(CameraLens.Back, CameraLensRouter.inferLens("back", "check this please"))
        assertEquals(CameraLens.Back, CameraLensRouter.inferLens(null, "look closely"))
    }

    @Test
    fun cameraSeeToolIsRegisteredWithValidSchema() {
        assertNotNull(Capabilities.of("camera_see"))
        val decl = CameraTools.all().single { it.name == "camera_see" }.declaration()
        val params = decl.getJSONObject("parameters")
        val props = params.getJSONObject("properties")
        assertTrue(props.has("lens"))
        assertTrue(props.has("question"))
        val required = params.getJSONArray("required")
        assertEquals("lens", required.getString(0))
    }
}
