package app.shilex.android.tools

import android.app.ActivityManager
import android.app.DownloadManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import app.shilex.android.control.ControlService
import app.shilex.android.notify.NotificationWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.roundToInt

/** Pure helper functions for [PhoneControlTools], unit-tested without an Android runtime. */
object PhoneControlRules {
    val VOLUME_STREAMS = listOf("media", "ring", "alarm", "notification", "call")
    val RINGER_MODES = listOf("normal", "vibrate", "silent")
    val DND_ACTIONS = listOf("dnd_on", "dnd_off", "dnd_priority", "dnd_alarms_only", "dnd_status")
    val SYSTEM_ACTIONS = listOf(
        "auto_rotate_on", "auto_rotate_off", "screen_timeout",
        "internet_panel", "wifi_panel", "volume_panel", "nfc_panel",
        "wifi_settings", "bluetooth_settings", "airplane_settings", "hotspot_settings",
        "display_settings", "sound_settings", "location_settings", "battery_settings",
        "storage_settings", "dnd_settings", "accessibility_settings", "security_settings",
        "developer_settings", "language_settings", "date_settings", "app_info",
        "share_text", "open_camera_photo", "open_camera_video", "open_downloads", "open_gallery",
        "clear_notifications",
    )

    /** Normalizes requested screen timeout to a valid Android value (15s to 10min). */
    fun normalizeTimeoutMs(seconds: Int): Int {
        val clampedSec = seconds.coerceIn(15, 600)
        return clampedSec * 1_000
    }

    /** Formats bytes to a clean decimal GB string (e.g. "42.3 GB"). */
    fun formatGb(bytes: Long): String {
        val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format(java.util.Locale.ENGLISH, "%.1f GB", gb.coerceAtLeast(0.0))
    }

    /** Formats bytes to integer MB. */
    fun toMb(bytes: Long): Long = (bytes / (1024L * 1024L)).coerceAtLeast(0L)
}

/**
 * Maximum Android phone-control tools using official OS APIs:
 * full device status telemetry, clipboard read/write/clear, per-stream volumes,
 * ringer mode, Do Not Disturb, auto-rotate, screen timeout, floating Quick Panels,
 * system settings jumpers, share sheet, camera/gallery shortcuts, and clearing notifications.
 */
object PhoneControlTools {
    fun all(): List<PhoneTool> = listOf(
        PhoneStatusTool,
        ClipboardControlTool,
        AudioControlTool,
        SystemControlTool,
    )

    private object PhoneStatusTool : PhoneTool {
        override val name = "phone_status"

        override fun declaration() = Schema.function(
            name,
            "Reads a complete real-time status snapshot of the user's phone: battery level/charging/temperature, " +
                "RAM free/total, storage free/total, Wi-Fi/mobile network type, Bluetooth state, airplane mode, " +
                "auto-rotate, screen timeout, brightness %, all volume levels (media/ring/alarm/notification/call), " +
                "ringer mode, Do Not Disturb state, and active Jarvis permissions.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val ctx = host.context
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val batteryIntent = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
            val batteryPct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = bm?.isCharging == true
            val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val tempC = if (tempTenths > 0) String.format(java.util.Locale.ENGLISH, "%.1f°C", tempTenths / 10f) else "unknown"

            val am = ctx.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)

            val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
            val freeStorage = stat?.availableBytes ?: 0L
            val totalStorage = stat?.totalBytes ?: 0L

            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
            val network = when {
                caps == null -> "offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "connected"
            }

            val btOn = runCatching {
                val bt = ctx.getSystemService(BluetoothManager::class.java)
                bt?.adapter?.isEnabled
            }.getOrNull()

            val airplane = runCatching {
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            }.getOrDefault(false)
            val autoRotate = runCatching {
                Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 0
            }.getOrDefault(false)
            val timeoutSec = runCatching {
                Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 0) / 1000
            }.getOrDefault(0)
            val brightnessPct = runCatching {
                (Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100f / 255f).roundToInt()
            }.getOrDefault(-1)

            val audio = ctx.getSystemService(AudioManager::class.java)
            fun volPct(stream: Int): Int {
                val mgr = audio ?: return -1
                val max = mgr.getStreamMaxVolume(stream).coerceAtLeast(1)
                return (mgr.getStreamVolume(stream) * 100f / max).roundToInt().coerceIn(0, 100)
            }
            val ringer = when (audio?.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                AudioManager.RINGER_MODE_NORMAL -> "normal"
                else -> "unknown"
            }

            val nm = ctx.getSystemService(NotificationManager::class.java)
            val dndFilter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            val dndState = when (dndFilter) {
                NotificationManager.INTERRUPTION_FILTER_NONE -> "total_silence"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority_only"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms_only"
                else -> "off"
            }

            val summary = JSONObject()
                .put("status", "done")
                .put("battery_percent", batteryPct)
                .put("charging", charging)
                .put("battery_temp", tempC)
                .put("ram_free_mb", PhoneControlRules.toMb(memInfo.availMem))
                .put("ram_total_mb", PhoneControlRules.toMb(memInfo.totalMem))
                .put("storage_free", PhoneControlRules.formatGb(freeStorage))
                .put("storage_total", PhoneControlRules.formatGb(totalStorage))
                .put("network", network)
                .put("bluetooth_enabled", btOn?.toString() ?: "restricted")
                .put("airplane_mode", airplane)
                .put("auto_rotate", autoRotate)
                .put("screen_timeout_seconds", timeoutSec)
                .put("brightness_percent", brightnessPct)
                .put("ringer_mode", ringer)
                .put("dnd_mode", dndState)
                .put(
                    "volumes",
                    JSONObject()
                        .put("media", volPct(AudioManager.STREAM_MUSIC))
                        .put("ring", volPct(AudioManager.STREAM_RING))
                        .put("alarm", volPct(AudioManager.STREAM_ALARM))
                        .put("notification", volPct(AudioManager.STREAM_NOTIFICATION))
                        .put("call", volPct(AudioManager.STREAM_VOICE_CALL)),
                )
                .put(
                    "permissions",
                    JSONObject()
                        .put("write_settings", Settings.System.canWrite(ctx))
                        .put("dnd_access", nm?.isNotificationPolicyAccessGranted == true)
                        .put("accessibility", ControlService.instance != null)
                        .put("notification_access", NotificationWatch.allowed(ctx)),
                )
            return summary
        }
    }

    private object ClipboardControlTool : PhoneTool {
        override val name = "clipboard_control"

        override fun declaration() = Schema.function(
            name,
            "Reads, copies text to, or clears the phone's clipboard.",
            Schema.string("action", "What to do with the clipboard.", required = true, choices = listOf("read", "write", "clear")),
            Schema.string("text", "Text to copy when action='write'."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val action = args.text("action").lowercase()
            return withContext(Dispatchers.Main) {
                val cm = host.context.getSystemService(ClipboardManager::class.java)
                    ?: return@withContext Results.failed("unavailable", "Clipboard service is unavailable.")
                when (action) {
                    "write" -> {
                        val text = args.text("text")
                        if (text.isEmpty()) return@withContext Results.failed("empty_text", "Tell me what text to copy.")
                        runCatching {
                            cm.setPrimaryClip(ClipData.newPlainText("Jarvis", text))
                            Results.done("Copied to clipboard.")
                        }.getOrElse { Results.failed("clipboard_failed", "Could not copy to clipboard.") }
                    }
                    "clear" -> runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            cm.clearPrimaryClip()
                        } else {
                            cm.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                        Results.done("Clipboard cleared.")
                    }.getOrElse { Results.failed("clipboard_failed", "Could not clear clipboard.") }
                    "read" -> runCatching {
                        val clip = cm.primaryClip
                        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(host.context)?.toString()?.trim().orEmpty()
                        if (text.isEmpty()) {
                            Results.done("Clipboard is empty (or Android blocked reading it in the background).")
                        } else {
                            Results.done("Clipboard contains:\n${text.take(800)}")
                        }
                    }.getOrElse { Results.failed("clipboard_failed", "Android blocked reading the clipboard right now.") }
                    else -> Results.failed("bad_action", "Use read, write, or clear.")
                }
            }
        }
    }

    private object AudioControlTool : PhoneTool {
        override val name = "audio_control"

        override fun declaration() = Schema.function(
            name,
            "Advanced audio control: set/raise/lower any specific volume stream (media, ring, alarm, notification, call), " +
                "switch ringer mode (normal, vibrate, silent), or control Do Not Disturb (dnd_on, dnd_off, dnd_priority, dnd_alarms_only, dnd_status).",
            Schema.string("stream", "Volume stream when adjusting volume.", choices = PhoneControlRules.VOLUME_STREAMS),
            Schema.string("volume_action", "set, up, or down.", choices = listOf("set", "up", "down")),
            Schema.integer("percent", "0 to 100 when volume_action='set'."),
            Schema.string("ringer_mode", "Optional ringer mode: normal, vibrate, or silent.", choices = PhoneControlRules.RINGER_MODES),
            Schema.string("dnd_action", "Optional Do Not Disturb action.", choices = PhoneControlRules.DND_ACTIONS),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val ctx = host.context
            val audio = ctx.getSystemService(AudioManager::class.java)
                ?: return Results.failed("unavailable", "Audio service unavailable.")
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val updates = mutableListOf<String>()

            // 1. Per-stream volume
            val streamArg = args.text("stream").lowercase()
            val volAction = args.text("volume_action").lowercase()
            if (streamArg.isNotEmpty() && volAction.isNotEmpty()) {
                val streamId = when (streamArg) {
                    "media" -> AudioManager.STREAM_MUSIC
                    "ring" -> AudioManager.STREAM_RING
                    "alarm" -> AudioManager.STREAM_ALARM
                    "notification" -> AudioManager.STREAM_NOTIFICATION
                    "call" -> AudioManager.STREAM_VOICE_CALL
                    else -> return Results.failed("bad_stream", "Choose media, ring, alarm, notification, or call.")
                }
                val max = audio.getStreamMaxVolume(streamId).coerceAtLeast(1)
                val ok = runCatching {
                    when (volAction) {
                        "set" -> {
                            val pct = args.optInt("percent", -1)
                            if (pct !in 0..100) return Results.failed("bad_percent", "Give a volume percent from 0 to 100.")
                            val target = (pct * max / 100f).roundToInt().coerceIn(0, max)
                            audio.setStreamVolume(streamId, target, AudioManager.FLAG_SHOW_UI)
                            updates += "$streamArg volume set to $pct%"
                        }
                        "up" -> {
                            audio.adjustStreamVolume(streamId, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                            val nowPct = (audio.getStreamVolume(streamId) * 100f / max).roundToInt()
                            updates += "$streamArg volume raised to $nowPct%"
                        }
                        "down" -> {
                            audio.adjustStreamVolume(streamId, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                            val nowPct = (audio.getStreamVolume(streamId) * 100f / max).roundToInt()
                            updates += "$streamArg volume lowered to $nowPct%"
                        }
                        else -> return Results.failed("bad_action", "Use set, up, or down.")
                    }
                    true
                }.getOrDefault(false)
                if (!ok) {
                    return Results.failed("restricted", "Phone blocked changing $streamArg volume (Do Not Disturb may be active).")
                }
            }

            // 2. Ringer mode
            val ringerArg = args.text("ringer_mode").lowercase()
            if (ringerArg.isNotEmpty()) {
                if (ringerArg == "silent" && nm?.isNotificationPolicyAccessGranted != true) {
                    host.startNow(
                        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                        "Do Not Disturb access",
                        "Silent mode ke liye Do Not Disturb access allow karein.",
                    )
                    return Results.failed(
                        "needs_dnd_access",
                        "Opened Do Not Disturb access settings. Tell the user to enable Jarvis there so Silent mode and DND can work automatically.",
                    )
                }
                val targetMode = when (ringerArg) {
                    "normal" -> AudioManager.RINGER_MODE_NORMAL
                    "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                    "silent" -> AudioManager.RINGER_MODE_SILENT
                    else -> return Results.failed("bad_ringer", "Choose normal, vibrate, or silent.")
                }
                runCatching {
                    audio.ringerMode = targetMode
                    updates += "ringer set to $ringerArg"
                }.onFailure {
                    return Results.failed("restricted", "Phone blocked changing ringer mode to $ringerArg.")
                }
            }

            // 3. Do Not Disturb
            val dndArg = args.text("dnd_action").lowercase()
            if (dndArg.isNotEmpty()) {
                if (nm == null) return Results.failed("unavailable", "Notification service unavailable.")
                if (dndArg == "dnd_status") {
                    val label = when (nm.currentInterruptionFilter) {
                        NotificationManager.INTERRUPTION_FILTER_NONE -> "Total Silence"
                        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "Priority Only"
                        NotificationManager.INTERRUPTION_FILTER_ALARMS -> "Alarms Only"
                        else -> "Off"
                    }
                    updates += "DND is $label (access granted=${nm.isNotificationPolicyAccessGranted})"
                } else {
                    if (!nm.isNotificationPolicyAccessGranted) {
                        host.startNow(
                            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                            "Do Not Disturb access",
                            "Do Not Disturb control ke liye permission allow karein.",
                        )
                        return Results.failed(
                            "needs_dnd_access",
                            "Opened Do Not Disturb access settings. Once enabled, I can turn DND on or off directly.",
                        )
                    }
                    val filter = when (dndArg) {
                        "dnd_on" -> NotificationManager.INTERRUPTION_FILTER_NONE
                        "dnd_priority" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        "dnd_alarms_only" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
                        "dnd_off" -> NotificationManager.INTERRUPTION_FILTER_ALL
                        else -> return Results.failed("bad_dnd", "Unknown DND action.")
                    }
                    nm.setInterruptionFilter(filter)
                    updates += when (dndArg) {
                        "dnd_on" -> "Do Not Disturb turned ON (total silence)"
                        "dnd_priority" -> "Do Not Disturb set to priority only"
                        "dnd_alarms_only" -> "Do Not Disturb set to alarms only"
                        else -> "Do Not Disturb turned OFF"
                    }
                }
            }

            if (updates.isEmpty()) {
                return Results.failed("no_action", "Specify stream+volume_action, ringer_mode, or dnd_action.")
            }
            return Results.done(updates.joinToString(", ") + ".")
        }
    }

    private object SystemControlTool : PhoneTool {
        override val name = "system_control"

        override fun declaration() = Schema.function(
            name,
            "Controls Android system features directly or opens floating Quick Panels/settings pages: " +
                "auto-rotate on/off, screen timeout (seconds 15-600), floating Internet/Wi-Fi/Volume/NFC panels, " +
                "settings pages (wifi, bluetooth, airplane, hotspot, display, sound, location, battery, storage, dnd, accessibility, security, developer, language, date, app_info), " +
                "share_text via Android Share Sheet, open camera (photo/video), downloads, gallery, or clear_notifications.",
            Schema.string("action", "System action to run.", required = true, choices = PhoneControlRules.SYSTEM_ACTIONS),
            Schema.integer("seconds", "For screen_timeout: seconds between 15 and 600."),
            Schema.string("text", "For share_text: text or note to share."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val ctx = host.context
            val action = args.text("action").lowercase()
            return when (action) {
                "auto_rotate_on", "auto_rotate_off" -> {
                    if (!Settings.System.canWrite(ctx)) {
                        host.startNow(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                            "Modify system settings",
                            "Auto-rotate badalne ke liye Modify system settings allow karein.",
                        )
                        return Results.failed("needs_write_settings", "Ask the user to allow Modify system settings for auto-rotate.")
                    }
                    val enabled = if (action == "auto_rotate_on") 1 else 0
                    runCatching {
                        Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, enabled)
                        Results.done("Auto-rotate turned ${if (enabled == 1) "ON" else "OFF"}.")
                    }.getOrElse { Results.failed("failed", "Could not change auto-rotate.") }
                }
                "screen_timeout" -> {
                    if (!Settings.System.canWrite(ctx)) {
                        host.startNow(
                            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                            "Modify system settings",
                            "Screen timeout badalne ke liye Modify system settings allow karein.",
                        )
                        return Results.failed("needs_write_settings", "Ask the user to allow Modify system settings for screen timeout.")
                    }
                    val ms = PhoneControlRules.normalizeTimeoutMs(args.optInt("seconds", 60))
                    runCatching {
                        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, ms)
                        Results.done("Screen timeout set to ${ms / 1000} seconds.")
                    }.getOrElse { Results.failed("failed", "Could not update screen timeout.") }
                }
                "clear_notifications" -> {
                    val count = NotificationWatch.cancelAllDismissible()
                    when {
                        count < 0 -> Results.failed("needs_notification_access", "Notification access is off. Ask the user to enable Notification access in Settings.")
                        count == 0 -> Results.done("No dismissible notifications to clear.")
                        else -> Results.done("Cleared $count notification(s).")
                    }
                }
                "share_text" -> {
                    val text = args.text("text")
                    if (text.isEmpty()) return Results.failed("empty_text", "Tell me what text to share.")
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, text)
                    host.openApp(Intent.createChooser(send, "Share via"), "Share sheet", "Opened the share menu.")
                }
                "open_camera_photo" -> host.openApp(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), "Camera", "Opening Camera.")
                "open_camera_video" -> host.openApp(Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA), "Video Camera", "Opening Video Camera.")
                "open_downloads" -> host.openApp(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS), "Downloads", "Opening Downloads.")
                "open_gallery" -> host.openApp(
                    Intent(Intent.ACTION_VIEW).setType("image/*"),
                    "Gallery",
                    "Opening Gallery.",
                )
                "internet_panel" -> openPanelOrFallback(host, "android.settings.panel.action.INTERNET_CONNECTIVITY", Settings.ACTION_WIFI_SETTINGS, "Internet panel")
                "wifi_panel" -> openPanelOrFallback(host, "android.settings.panel.action.WIFI", Settings.ACTION_WIFI_SETTINGS, "Wi-Fi panel")
                "volume_panel" -> openPanelOrFallback(host, "android.settings.panel.action.VOLUME", Settings.ACTION_SOUND_SETTINGS, "Volume panel")
                "nfc_panel" -> openPanelOrFallback(host, "android.settings.panel.action.NFC", Settings.ACTION_NFC_SETTINGS, "NFC panel")
                "wifi_settings" -> host.startNow(Intent(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings", "Opened Wi-Fi settings.")
                "bluetooth_settings" -> host.startNow(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth settings", "Opened Bluetooth settings.")
                "airplane_settings" -> host.startNow(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), "Airplane mode settings", "Opened Airplane mode settings.")
                "hotspot_settings" -> host.startNow(
                    Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
                    "Hotspot settings",
                    "Opened Hotspot & Tethering settings.",
                ).let { res ->
                    if (res.optString("status") == "done") res
                    else host.startNow(Intent(Settings.ACTION_WIRELESS_SETTINGS), "Network settings", "Opened Network & Hotspot settings.")
                }
                "display_settings" -> host.startNow(Intent(Settings.ACTION_DISPLAY_SETTINGS), "Display settings", "Opened Display settings.")
                "sound_settings" -> host.startNow(Intent(Settings.ACTION_SOUND_SETTINGS), "Sound settings", "Opened Sound settings.")
                "location_settings" -> host.startNow(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "Location settings", "Opened Location settings.")
                "battery_settings" -> host.startNow(Intent(Intent.ACTION_POWER_USAGE_SUMMARY), "Battery settings", "Opened Battery settings.")
                "storage_settings" -> host.startNow(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS), "Storage settings", "Opened Storage settings.")
                "dnd_settings" -> host.startNow(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "DND access settings", "Opened Do Not Disturb settings.")
                "accessibility_settings" -> host.startNow(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), "Accessibility settings", "Opened Accessibility settings.")
                "security_settings" -> host.startNow(Intent(Settings.ACTION_SECURITY_SETTINGS), "Security settings", "Opened Security settings.")
                "developer_settings" -> host.startNow(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), "Developer options", "Opened Developer options.")
                "language_settings" -> host.startNow(Intent(Settings.ACTION_LOCALE_SETTINGS), "Language settings", "Opened Language settings.")
                "date_settings" -> host.startNow(Intent(Settings.ACTION_DATE_SETTINGS), "Date & Time settings", "Opened Date & Time settings.")
                "app_info" -> host.startNow(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                    "App info",
                    "Opened Jarvis app info.",
                )
                else -> Results.failed("bad_action", "Unknown system action '$action'.")
            }
        }

        private fun openPanelOrFallback(host: ToolHost, panelAction: String, fallbackAction: String, label: String): JSONObject {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val res = host.startNow(Intent(panelAction), label, "Opened $label.")
                if (res.optString("status") == "done") return res
            }
            return host.startNow(Intent(fallbackAction), label, "Opened $label settings.")
        }
    }
}
