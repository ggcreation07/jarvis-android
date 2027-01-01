package app.shilex.android.tools

import android.Manifest
import app.shilex.android.camera.CameraLens
import app.shilex.android.camera.CameraLensRouter
import app.shilex.android.camera.SilentCameraCapture
import app.shilex.android.control.SightAim
import app.shilex.android.data.KeyVault
import app.shilex.android.data.Network
import org.json.JSONObject

/**
 * Silent backend camera vision tools: captures a single frame from either the Back or Front
 * camera completely in the backend (zero on-screen camera UI/preview) and answers questions about
 * what is seen.
 */
object CameraTools {
    fun all(): List<PhoneTool> = listOf(CameraSeeTool, LiveCameraShareTool)

    private object LiveCameraShareTool : PhoneTool {
        override val name = "live_camera_share"

        override fun declaration() = Schema.function(
            name,
            "Starts, switches, or stops continuous live camera streaming directly into this Gemini Live voice session (silently, no viewfinder on screen). " +
                "Use action=\"start\" when the user says 'live camera dekho', 'camera share karo', 'watch through my camera', or 'guide me live'. " +
                "Use action=\"stop\" when they say 'camera band karo' or 'stop camera stream'. Switch between \"back\" and \"front\" anytime.",
            Schema.string("action", "start or stop live camera video streaming.", required = true, choices = listOf("start", "stop")),
            Schema.string("lens", "Camera lens to stream: back or front (default: back).", choices = listOf("back", "front")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val stop = args.text("action").equals("stop", ignoreCase = true)
            if (stop) {
                val res = host.setLiveCameraSharing(false, CameraLens.Back)
                return if (res.ok) Results.done(res.message) else Results.failed(res.code, res.message)
            }
            if (!host.hasPermission(Manifest.permission.CAMERA)) {
                host.requestPermission(Manifest.permission.CAMERA)
                return Results.needsPermission("Camera")
            }
            val lens = CameraLensRouter.inferLens(args.text("lens"), host.recentUserSpeech())
            val res = host.setLiveCameraSharing(true, lens)
            return if (res.ok) Results.done(res.message) else Results.failed(res.code, res.message)
        }
    }

    private object CameraSeeTool : PhoneTool {
        override val name = "camera_see"

        override fun declaration() = Schema.function(
            name,
            "Silently captures a single photo in the backend (NO camera UI or preview is ever shown on screen) from either " +
                "the \"back\" or \"front\" camera and visually inspects it to answer the user's question. " +
                "Use lens=\"back\" when the user asks what is in front of them, around them, or what an object/text is " +
                "(e.g. 'dekho mere samne kya hai', 'ye kya hai', 'what is in front of me', 'back camera'). " +
                "Use lens=\"front\" when the user asks how they look or asks about themselves/face/outfit " +
                "(e.g. 'main kaisa dikh raha hoon', 'main kaisi lag rahi hoon', 'how do I look', 'front camera', 'selfie').",
            Schema.string(
                "lens",
                "Which camera lens to use silently: \"back\" for what's in front of the phone/user, or \"front\" for looking at the user themselves.",
                required = true,
                choices = listOf("back", "front"),
            ),
            Schema.string(
                "question",
                "The user's question or what to check/describe in the camera view.",
            ),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            if (!host.hasPermission(Manifest.permission.CAMERA)) {
                host.requestPermission(Manifest.permission.CAMERA)
                return Results.needsPermission("Camera")
            }

            val key = KeyVault(host.context).read(KeyVault.GEMINI_KEY)
                ?: return Results.failed("no_key", "Camera vision needs the Gemini key in Settings.")

            val rawQuestion = args.text("question")
            val combinedIntentContext = listOf(rawQuestion, host.recentUserSpeech())
                .filter { it.isNotBlank() }
                .joinToString(" ")
            val lens = CameraLensRouter.inferLens(args.text("lens"), combinedIntentContext)

            return when (val shot = SilentCameraCapture.captureSingleFrame(host.context, lens)) {
                is SilentCameraCapture.Outcome.Failed -> {
                    if (shot.code == "needs_permission") {
                        host.requestPermission(Manifest.permission.CAMERA)
                        Results.needsPermission("Camera")
                    } else {
                        Results.failed(shot.code, shot.message)
                    }
                }
                is SilentCameraCapture.Outcome.Captured -> {
                    host.sendLiveFrame(shot.jpeg)
                    val query = rawQuestion.ifEmpty { host.recentUserSpeech() }
                    when (
                        val seen = SightAim(
                            host.http,
                            key,
                            lowBandwidth = Network.isPoorOrOffline(host.context),
                        ).describeCameraFrame(
                            jpegBytes = shot.jpeg,
                            isFrontCamera = shot.lens == CameraLens.Front,
                            question = query,
                        )
                    ) {
                        is SightAim.DescribeOutcome.Ready -> Results.done(
                            "Silent ${shot.lens.label.lowercase()} camera frame analyzed in backend (no camera shown on screen):\n" +
                                seen.description,
                        )
                        is SightAim.DescribeOutcome.Failed -> Results.failed("vision_failed", seen.message)
                    }
                }
            }
        }
    }
}
