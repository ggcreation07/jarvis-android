package app.shilex.android.local

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.shilex.android.Branding
import app.shilex.android.Diag
import app.shilex.android.control.ControlService
import app.shilex.android.control.GoogleMapsPip
import app.shilex.android.notify.BusyCallManager
import app.shilex.android.notify.IncomingFormatter
import app.shilex.android.notify.IncomingMonitor
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.notify.Replies
import app.shilex.android.tools.AppMatch
import app.shilex.android.tools.InfoTools
import app.shilex.android.tools.InstalledApp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** What a local command did: a short reply, or "let Gemini handle it" ([handOff]). */
/** [followUp]: listen again at once (no wake word), e.g. for the next number. */
data class LocalResult(
    val reply: String,
    val handOff: Boolean = false,
    val followUp: Boolean = false,
    val awaitingConsent: Boolean = false,
)

/** Carries out [LocalCommand]s on the phone. No network, no Gemini. */
class LocalActions(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    private val nav = NavActions(context)

    fun run(command: LocalCommand, heardFrom: Long = android.os.SystemClock.elapsedRealtime()): LocalResult = when (command) {
        is LocalCommand.SetVolume -> setVolume(command.percent)
        is LocalCommand.StepVolume -> {
            val direction = if (command.up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
            LocalResult("Volume ${volumePercent()} percent.")
        }
        is LocalCommand.SetBrightness -> brightnessSync(command.percent, null)
        is LocalCommand.StepBrightness -> brightnessSync(null, command.up)
        is LocalCommand.Mute -> mute(command.on)
        is LocalCommand.Media -> media(command.key)
        is LocalCommand.Torch -> torch(command.on)
        LocalCommand.Battery -> battery()
        LocalCommand.Time -> LocalResult("It's ${SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date())}.")
        LocalCommand.Date -> LocalResult("Today is ${SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date())}.")
        is LocalCommand.Timer -> clock(
            Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, command.seconds),
            "Timer set for ${describe(command.seconds)}.",
        )
        is LocalCommand.Alarm -> alarm(command)
        is LocalCommand.OpenApp -> openApp(command.name)
        LocalCommand.Stop -> {
            // "Cancel": also answers a waiting Allow card with Cancel and takes the numbers down.
            ControlService.instance?.overlay?.cancelPending()
            ControlService.instance?.numbers?.hide()
            LocalResult("Okay.")
        }
        LocalCommand.Back, LocalCommand.Home, is LocalCommand.Scroll, LocalCommand.ShowNumbers, LocalCommand.ShowGrid,
        LocalCommand.HideNumbers, is LocalCommand.TapNumber, is LocalCommand.PlayVideo, LocalCommand.HandsFreeOff, LocalCommand.SkipAd,
        is LocalCommand.TapLabel, LocalCommand.Help, LocalCommand.StopListening, LocalCommand.TurnOff,
        -> nav.run(command, heardFrom)
        is LocalCommand.Developer -> developerInfo(command.field)
        is LocalCommand.NavigateMap -> openGoogleMapsPip(command.destination, command.mode)
        LocalCommand.CloseMap -> closeGoogleMaps()
        is LocalCommand.CallControl -> handleCallControl(command.accept)
        LocalCommand.ReadMessage -> handleReadMessage()
        is LocalCommand.ReplyMessage -> handleReplyMessage(command.text)
        LocalCommand.WhoAmI -> handleWhoAmI()
        LocalCommand.WhoAreYou -> handleWhoAreYou()
        is LocalCommand.SetBusyCallMode -> handleSetBusyCallMode(command.on)
        LocalCommand.HandleBusyCall -> handleBusyCall()
    }

    private fun setVolume(percent: Int): LocalResult {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (percent * max / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
        return LocalResult("Volume ${volumePercent()} percent.")
    }

    private fun volumePercent(): Int =
        audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    suspend fun setBrightnessSuspend(percent: Int?, up: Boolean?): LocalResult {
        applyBrightnessDirect(percent, up)?.let { pct ->
            return LocalResult("Brightness $pct percent kar di hai.")
        }
        val service = ControlService.instance
        if (service != null) {
            val adjusted = service.adjustBrightnessViaQuickSettings(percent, up)
            if (adjusted != null) {
                return LocalResult("Brightness $adjusted percent kar di hai.")
            }
        }
        return openWriteSettingsPrompt()
    }

    private fun brightnessSync(percent: Int?, up: Boolean?): LocalResult {
        applyBrightnessDirect(percent, up)?.let { pct ->
            return LocalResult("Brightness $pct percent kar di hai.")
        }
        val service = ControlService.instance
        if (service != null) {
            CoroutineScope(Dispatchers.Main).launch {
                service.adjustBrightnessViaQuickSettings(percent, up)
            }
            val msg = when {
                percent == 100 -> "Quick Settings slider se brightness full kar raha hoon."
                percent != null -> "Quick Settings slider se brightness $percent percent kar raha hoon."
                up == true -> "Quick Settings slider se brightness badha raha hoon."
                else -> "Quick Settings slider se brightness kam kar raha hoon."
            }
            return LocalResult(msg)
        }
        return openWriteSettingsPrompt()
    }

    private fun applyBrightnessDirect(percent: Int?, up: Boolean?): Int? {
        if (!Settings.System.canWrite(context)) return null
        return runCatching {
            val cr = context.contentResolver
            Settings.System.putInt(
                cr,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            val currentRaw = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128).coerceIn(0, 255)
            val currentPct = (currentRaw * 100f / 255f).roundToInt().coerceIn(1, 100)
            val targetPct = when {
                percent != null -> percent.coerceIn(1, 100)
                up == true -> (currentPct + 20).coerceIn(5, 100)
                up == false -> (currentPct - 20).coerceIn(5, 100)
                else -> currentPct
            }
            val targetRaw = (targetPct * 255f / 100f).roundToInt().coerceIn(3, 255)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, targetRaw)
            targetPct
        }.onFailure {
            Diag.w("local: direct brightness failed (${it.javaClass.simpleName})")
        }.getOrNull()
    }

    private fun openWriteSettingsPrompt(): LocalResult {
        if (canOpenApps()) {
            start(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
            )
        }
        return LocalResult(
            "Brightness adjust karne ke liye Settings mein Modify system settings allow karein ya Phone control on karein.",
        )
    }

    /** Media muted, and calls set to vibrate (silent needs Do Not Disturb access). */
    private fun mute(on: Boolean): LocalResult {
        val direction = if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        val ringer = runCatching {
            audio.ringerMode = if (on) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        }.isSuccess
        return when {
            on && ringer -> LocalResult("Muted. Calls will vibrate.")
            on -> LocalResult("Media muted.")
            else -> LocalResult("Sound is back on.")
        }
    }

    private fun media(key: MediaKey): LocalResult {
        val code = when (key) {
            MediaKey.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaKey.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaKey.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaKey.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return LocalResult("") // the music itself is the answer
    }

    private fun torch(on: Boolean): LocalResult {
        val camera = context.getSystemService(CameraManager::class.java)
        val id = camera.cameraIdList.firstOrNull {
            camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return LocalResult("This phone has no flashlight.")
        return runCatching { camera.setTorchMode(id, on) }
            .map { LocalResult(if (on) "Flashlight on." else "Flashlight off.") }
            .getOrElse { LocalResult("The camera is busy, so the flashlight can't change.") }
    }

    private fun battery(): LocalResult {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return LocalResult("Battery is at $level percent" + if (battery.isCharging) ", charging." else ".")
    }

    private fun alarm(command: LocalCommand.Alarm): LocalResult {
        val hour = resolveHour(command, Calendar.getInstance())
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, command.minute)
        val shown = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, command.minute)
        }
        return clock(intent, "Alarm set for ${SimpleDateFormat("h:mm a", Locale.ENGLISH).format(shown.time)}.")
    }

    private fun clock(intent: Intent, done: String): LocalResult {
        if (!canOpenApps()) return LocalResult("", handOff = true)
        return if (start(intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true))) LocalResult(done) else LocalResult("The Clock app didn't accept it.")
    }

    /**
     * The first recogniser guess that is a phone command, passing over "open X" when no app is
     * called X ("tab start" heard for "tap star": the next guess wins).
     */
    fun pick(alternatives: List<String>, assistantName: String = ""): LocalCommand? {
        val found = alternatives.mapNotNull { LocalRouter.match(it, assistantName) }
        val real = found.firstOrNull { it !is LocalCommand.OpenApp || apps(it.name).isNotEmpty() }
        // With numbers on screen the user is navigating: an "open" of no real app is a mishearing.
        return real ?: found.firstOrNull()?.takeUnless { it is LocalCommand.OpenApp && ControlService.instance?.numbers?.showing == true }
    }

    private fun apps(name: String): List<InstalledApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return AppMatch.find(name, pm.queryIntentActivities(launcher, 0).map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) })
    }

    private fun openApp(name: String): LocalResult {
        val pm = context.packageManager
        val matches = apps(name)
        // Several matches need a question, and opening from the background needs phone control.
        if (matches.size != 1 || !canOpenApps()) {
            return if (matches.isEmpty()) LocalResult("I couldn't find an app called $name.") else LocalResult("", handOff = true)
        }
        val app = matches.single()
        val intent = pm.getLaunchIntentForPackage(app.packageName) ?: return LocalResult("${app.label} can't be opened from outside.")
        return if (start(intent)) LocalResult("") else LocalResult("${app.label} didn't open.")
    }

    private fun developerInfo(field: DeveloperField): LocalResult = when (field) {
        DeveloperField.Name -> LocalResult("The developer is ${Branding.SOCIAL_NAME}.")
        DeveloperField.Nickname -> LocalResult("The developer's nickname is ${Branding.DEVELOPER_NICKNAME}.")
        DeveloperField.SocialName -> LocalResult("The developer's social media name is ${Branding.SOCIAL_NAME}.")
        DeveloperField.InstagramId -> LocalResult("The developer's Instagram is @${Branding.INSTAGRAM_HANDLE}.")
        DeveloperField.OpenInstagram -> {
            val intent = InfoTools.developerInstagramIntent(context)
            if (start(intent)) LocalResult("Opening ${Branding.SOCIAL_NAME} on Instagram.") else LocalResult("", handOff = true)
        }
        DeveloperField.SecondInstagramId -> LocalResult("The developer's second Instagram is @${Branding.INSTAGRAM_SECOND_HANDLE}.")
        DeveloperField.OpenSecondInstagram -> {
            val intent = InfoTools.developerInstagramIntent(context, secondary = true)
            if (start(intent)) LocalResult("Opening @${Branding.INSTAGRAM_SECOND_HANDLE} on Instagram.") else LocalResult("", handOff = true)
        }
        DeveloperField.Facebook -> LocalResult("Haan, ${Branding.SOCIAL_NAME} Facebook par hain. Boliye to unka Facebook profile open kar doon?")
        DeveloperField.OpenFacebook -> {
            val intent = InfoTools.developerFacebookIntent(context)
            if (start(intent)) LocalResult("Opening ${Branding.SOCIAL_NAME}'s Facebook profile.") else LocalResult("", handOff = true)
        }
        DeveloperField.Editing -> LocalResult("${Branding.SOCIAL_NAME} is ${Branding.DEVELOPER_VIDEO_BIO.replaceFirstChar { it.lowercase() }}")
        DeveloperField.Skills -> LocalResult("${Branding.DEVELOPER_VIDEO_BIO} ${Branding.DEVELOPER_SECURITY_BIO}")
    }

    private fun openGoogleMapsPip(destination: String, mode: String): LocalResult {
        val normalized = GoogleMapsPip.normalizeMode(mode)
        val returnTo = GoogleMapsPip.captureReturnTarget(context)
        val intent = GoogleMapsPip.navigationIntent(context, destination, normalized)
        if (!canOpenApps()) {
            return LocalResult("", handOff = true)
        }
        if (!start(intent)) {
            return LocalResult("Google Maps open nahi ho paya.")
        }
        if (ControlService.instance != null && normalized != "transit") {
            GoogleMapsPip.shrinkToPipAsync(context, returnTo, normalized)
            return LocalResult("Google Maps mein $destination ki direction laga di hai, abhi small window mein aa jayega.")
        }
        return LocalResult("Google Maps mein $destination ki direction laga di hai. Small window ke liye Home button dabayein ya Phone control on karein.")
    }

    private fun closeGoogleMaps(): LocalResult {
        val service = ControlService.instance
        return when {
            service != null && service.exitGoogleMapsNavigation() -> LocalResult("Google Maps navigation band kar di.")
            service != null && !service.isGoogleMapsOpen() -> LocalResult("Google Maps pehle se band hai.")
            else -> LocalResult("Google Maps ke small window par tap karke close kar dein.")
        }
    }

    private fun handleCallControl(accept: Boolean): LocalResult {
        val outcome = if (accept) IncomingMonitor.answerCall(context) else IncomingMonitor.rejectCall(context)
        return when (outcome) {
            is IncomingMonitor.CallOutcome.Done -> LocalResult(outcome.message)
            is IncomingMonitor.CallOutcome.NeedsPermission -> LocalResult(
                "Call control ke liye Settings mein Phone permission allow karein.",
            )
            is IncomingMonitor.CallOutcome.Failed -> LocalResult(outcome.message)
        }
    }

    private fun handleReadMessage(): LocalResult {
        if (!NotificationWatch.allowed(context)) {
            return LocalResult("Notification padhne ke liye Settings mein Notification access on karein.")
        }
        val entry = IncomingMonitor.latestMessage()
        if (entry != null) {
            IncomingMonitor.markRead(entry.id)
            return LocalResult(IncomingFormatter.readMessageText(entry.sender, entry.app, entry.text, isCode = entry.isCode))
        }
        val seen = NotificationWatch.since(System.currentTimeMillis() - 3 * 60 * 60 * 1000L)
            .lastOrNull { it.packageName != context.packageName && it.packageName !in setOf("android", "com.android.systemui") && (it.title.isNotBlank() || it.text.isNotBlank()) }
            ?: return LocalResult("Abhi koi naya notification ya message nahi mila hai.")
        val kind = app.shilex.android.notify.Triage.classify(seen).kind
        return LocalResult(
            IncomingFormatter.readNotificationText(
                app = seen.app,
                title = seen.title,
                text = seen.text,
                isCode = kind == app.shilex.android.notify.Triage.Kind.Code,
            ),
        )
    }

    private fun handleReplyMessage(text: String): LocalResult {
        val id = IncomingMonitor.latestReplyId() ?: return LocalResult("", handOff = true)
        val readBack = Replies.prepare(id, text, System.currentTimeMillis()) ?: return LocalResult("", handOff = true)
        return LocalResult(readBack, awaitingConsent = true)
    }

    private fun handleWhoAmI(): LocalResult {
        val name = app.shilex.android.data.Settings(context).userName
        return if (name.isNotEmpty()) {
            LocalResult("Aapka naam $name hai.")
        } else {
            LocalResult("Abhi aapka naam save nahi hai. Settings mein jakar apna naam save kar sakte hain.")
        }
    }

    private fun handleWhoAreYou(): LocalResult {
        val settings = app.shilex.android.data.Settings(context)
        val name = settings.assistantName
        val role = if (settings.assistantCategory == app.shilex.android.data.AssistantCategory.Female) {
            "main aapki AI assistant hoon"
        } else {
            "main aapka AI assistant hoon"
        }
        return LocalResult("Mera naam $name hai, $role.")
    }

    private fun handleSetBusyCallMode(on: Boolean): LocalResult {
        app.shilex.android.data.Settings(context).busyCallMode = on
        return if (on) {
            LocalResult("Busy call assistant mode on kar diya hai. Jab bhi call aayega, boliye call utha ke baat karo.")
        } else {
            LocalResult("Busy call assistant mode band kar diya hai.")
        }
    }

    private fun handleBusyCall(): LocalResult =
        when (val outcome = BusyCallManager.handleCall(context, answerFirst = true)) {
            is IncomingMonitor.CallOutcome.Done -> LocalResult(outcome.message)
            is IncomingMonitor.CallOutcome.NeedsPermission -> LocalResult(
                "Call control ke liye Settings mein Phone permission allow karein.",
            )
            is IncomingMonitor.CallOutcome.Failed -> LocalResult(outcome.message)
        }

    // Android lets apps with a running Accessibility service open other apps from the background.
    private fun canOpenApps() = ControlService.instance != null || Settings.canDrawOverlays(context)

    private fun start(intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Diag.w("local: couldn't start ${intent.action} (${it.javaClass.simpleName})") }.isSuccess

    companion object {
        /** 24-hour clock hour for an alarm; with no am/pm, the next time that hour comes round. */
        fun resolveHour(command: LocalCommand.Alarm, now: Calendar): Int {
            val h = command.hour
            return when (command.period) {
                Period.Am -> if (h == 12) 0 else h
                Period.Pm -> if (h == 12) 12 else h + 12
                null -> if (h > 12 || h == 0) {
                    h
                } else {
                    val minutesNow = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                    val morning = (h % 12) * 60 + command.minute
                    if (morning > minutesNow || morning + 12 * 60 <= minutesNow) h % 12 else h % 12 + 12
                }
            }
        }

        fun describe(seconds: Int): String {
            val h = seconds / 3600
            val m = seconds % 3600 / 60
            val s = seconds % 60
            return listOfNotNull(
                h.takeIf { it > 0 }?.let { "$it hour" + if (it > 1) "s" else "" },
                m.takeIf { it > 0 }?.let { "$it minute" + if (it > 1) "s" else "" },
                s.takeIf { it > 0 }?.let { "$it second" + if (it > 1) "s" else "" },
            ).joinToString(" ")
        }
    }
}
