package app.shilex.android.tools

import app.shilex.android.orb.MiniMapActivity
import app.shilex.android.orb.MiniMapWindow
import org.json.JSONObject

/** Voice-triggered directions in a floating mini-map window over any screen. */
object MapTools {
    fun all(): List<PhoneTool> = listOf(NavigateMap, CloseMap)

    private object NavigateMap : PhoneTool {
        override val name = "navigate_map"

        override fun declaration() = Schema.function(
            name,
            "Sets directions to a place and opens the map in a small floating window over any screen on the phone. " +
                "Use whenever the user says they want to go somewhere, asks for directions, route, rasta, or navigation to a place.",
            Schema.string("destination", "Destination place name or address, e.g. Pune Railway Station, India Gate, nearest petrol pump.", required = true),
            Schema.string("mode", "Travel mode: driving, two_wheeler, walking, or transit. Defaults to driving.", choices = listOf("driving", "two_wheeler", "walking", "transit")),
            Schema.boolean("full_navigation", "Set true only if the user explicitly asks to open full-screen Google Maps navigation instead of the small floating window."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val destination = args.text("destination")
            if (destination.isEmpty()) {
                return Results.failed("no_destination", "Ask the user where they want to go.")
            }
            val mode = MiniMapWindow.normalizeMode(args.text("mode"))
            val fullNav = args.optBoolean("full_navigation", false)
            if (fullNav) {
                MiniMapWindow.hide(host.context)
                val intent = MiniMapWindow.nativeNavigationIntent(host.context, destination, mode)
                return host.openApp(intent, "Google Maps", "Starting Google Maps navigation to $destination after you speak.")
            }
            if (MiniMapWindow.show(host.context, destination, mode)) {
                val gpsNote = if (MiniMapWindow.hasLocationPermission(host.context)) {
                    ""
                } else {
                    " They can tap Allow GPS on the mini map for live starting location."
                }
                return Results.done("Opened directions to $destination (${MiniMapWindow.modeLabel(mode)}) in a small floating map window on screen.$gpsNote")
            }
            val fallback = MiniMapActivity.intent(host.context, destination, mode)
            return host.openApp(
                fallback,
                "Mini Map",
                "Opening directions to $destination in a small map window after you speak.",
            )
        }
    }

    private object CloseMap : PhoneTool {
        override val name = "close_map"

        override fun declaration() = Schema.function(
            name,
            "Closes the small floating map window if it is currently open on screen.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            if (!MiniMapWindow.isShowing) {
                return Results.done("The mini map window is already closed.")
            }
            MiniMapWindow.hide(host.context)
            return Results.done("Closed the mini map window.")
        }
    }
}
