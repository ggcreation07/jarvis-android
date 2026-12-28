package app.shilex.android.tools

import app.shilex.android.control.ControlService
import app.shilex.android.control.GoogleMapsPip
import org.json.JSONObject

/** Voice-triggered Google Maps turn-by-turn navigation that shrinks directly into Google Maps's PiP small window. */
object MapTools {
    fun all(): List<PhoneTool> = listOf(NavigateMap, CloseMap)

    private object NavigateMap : PhoneTool {
        override val name = "navigate_map"

        override fun declaration() = Schema.function(
            name,
            "Sets directions in Google Maps and automatically puts Google Maps into its small floating Picture-in-Picture (PiP) window, " +
                "without leaving Google Maps in full screen. Use whenever the user asks for directions, route, rasta, navigation, or location to go somewhere.",
            Schema.string("destination", "Destination place name or address, e.g. Pune Railway Station, India Gate, nearest petrol pump.", required = true),
            Schema.string("mode", "Travel mode: driving, two_wheeler, walking, or transit. Defaults to driving.", choices = listOf("driving", "two_wheeler", "walking", "transit")),
            Schema.boolean("full_navigation", "Set true only if the user explicitly asks to keep Google Maps open in full screen instead of the small window."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val destination = args.text("destination")
            if (destination.isEmpty()) {
                return Results.failed("no_destination", "Ask the user where they want to go.")
            }
            val mode = GoogleMapsPip.normalizeMode(args.text("mode"))
            val fullNav = args.optBoolean("full_navigation", false)
            val intent = GoogleMapsPip.navigationIntent(host.context, destination, mode)

            if (fullNav || mode == "transit") {
                return host.openApp(intent, "Google Maps", "Opening Google Maps directions to $destination after you speak.")
            }

            val returnTo = GoogleMapsPip.captureReturnTarget(host.context)
            val hasControl = ControlService.instance != null
            val doneNote = if (hasControl) {
                "Starting Google Maps navigation to $destination (${GoogleMapsPip.modeLabel(mode)}) and shrinking Google Maps into its small PiP window automatically after you speak."
            } else {
                "Opening Google Maps navigation to $destination (${GoogleMapsPip.modeLabel(mode)}). Tell the user that Accessibility permission is off, so they can press Home once to put Google Maps into its small window (or turn on Accessibility permission for automatic small-window mode)."
            }

            return host.openApp(
                intent,
                "Google Maps",
                doneNote,
                then = if (hasControl) {
                    {
                        GoogleMapsPip.shrinkToPip(host.context, returnTo, mode)
                        null
                    }
                } else {
                    null
                },
            )
        }
    }

    private object CloseMap : PhoneTool {
        override val name = "close_map"

        override fun declaration() = Schema.function(
            name,
            "Stops and closes active Google Maps navigation / PiP small window.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val service = ControlService.instance
                ?: return Results.failed("control_off", "Accessibility permission is off. Tell the user to tap the Google Maps small window and press close.")
            if (!service.isGoogleMapsOpen()) {
                return Results.done("Google Maps isn't open right now.")
            }
            return if (service.exitGoogleMapsNavigation()) {
                Results.done("Closed Google Maps navigation.")
            } else {
                Results.done("Tell the user to tap the Google Maps small window and tap close to exit navigation.")
            }
        }
    }
}
