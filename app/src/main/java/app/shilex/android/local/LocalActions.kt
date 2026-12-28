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
import app.shilex.android.tools.AppTools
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
    val silent: Boolean = false,
)

/** Carries out [LocalCommand]s on the phone. No network, no Gemini. */
class LocalActions(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    private val nav = NavActions(context)

    fun run(command: LocalCommand, heardFrom: Long = android.os.SystemClock.elapsedRealtime()): LocalResult = when (command) {
        is LocalCommand.SetVolume -> setVolume(command.percent)
        is LocalCommand.StepVolume -> stepVolume(command.up)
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
        LocalCommand.OpenBugBounty -> {
            app.shilex.android.bugbounty.BugBountyNavigator.openDashboard()
            LocalResult("Opening Bug Bounty dashboard.")
        }
        LocalCommand.OpenBugBase -> {
            val program = app.shilex.android.bugbounty.BugBountyStore.get(context).selectedProgram()
            val url = program?.programUrl?.takeIf { it.startsWith("https://", true) }
                ?: program?.profileUrl?.takeIf { it.startsWith("https://", true) }
                ?: "https://bugbase.ai/"
            val ok = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            if (ok) LocalResult("Opening ${program?.name ?: "BugBase"} in your browser.") else LocalResult("Could not open browser.")
        }
    }

    private fun setVolume(percent: Int): LocalResult {
        val mgr = audio ?: return LocalResult("Audio control is unavailable on this device.")
        val clamped = percent.coerceIn(0, 100)
        return runCatching {
            val max = mgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = (clamped * max / 100f).roundToInt().coerceIn(0, max)
            mgr.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
            Diag.i("local: setVolume -> $clamped% ($target/$max)")
            LocalResult("Volume ${volumePercent()} percent.")
        }.getOrElse {
            Diag.w("local: setVolume failed (${it.javaClass.simpleName})")
            LocalResult("Phone restricted changing volume right now (check Do Not Disturb).")
        }
    }

    private fun stepVolume(up: Boolean): LocalResult {
        val mgr = audio ?: return LocalResult("Audio control is unavailable on this device.")
        val direction = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        return runCatching {
            repeat(2) { mgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
            mgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
            val pct = volumePercent()
            Diag.i("local: stepVolume(up=$up) -> $pct%")
            LocalResult("Volume $pct percent.")
        }.getOrElse {
            Diag.w("local: stepVolume failed (${it.javaClass.simpleName})")
            LocalResult("Phone restricted changing volume right now.")
        }
    }

    private fun volumePercent(): Int {
        val mgr = audio ?: return 0
        val max = mgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (mgr.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max).coerceIn(0, 100)
    }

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
            "Brightness adjust karne ke liye Settings mein Modify system settings allow karein ya Accessibility permission on karein.",
        )
    }

    /** Media muted, and calls set to vibrate (silent needs Do Not Disturb access). */
    private fun mute(on: Boolean): LocalResult {
        val mgr = audio ?: return LocalResult("Audio control is unavailable on this device.")
        val direction = if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        val mediaChanged = runCatching {
            mgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        }.onFailure { Diag.w("local: mute adjustStreamVolume failed (${it.javaClass.simpleName})") }.isSuccess
        val ringer = runCatching {
            mgr.ringerMode = if (on) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        }.onFailure { Diag.w("local: ringerMode change skipped (${it.javaClass.simpleName})") }.isSuccess
        Diag.i("local: mute=$on (media=$mediaChanged, ringer=$ringer)")
        return when {
            on && ringer -> LocalResult("Muted. Calls will vibrate.")
            on && mediaChanged -> LocalResult("Media muted.")
            !on && (mediaChanged || ringer) -> LocalResult("Sound is back on.")
            else -> LocalResult("Phone restricted audio mute changes right now.")
        }
    }

    private fun media(key: MediaKey): LocalResult {
        val mgr = audio ?: return LocalResult("Media control is unavailable.")
        val code = when (key) {
            MediaKey.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaKey.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaKey.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaKey.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        runCatching {
            mgr.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            mgr.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            Diag.i("local: media key=${key.name}")
        }.onFailure { Diag.w("local: media key failed (${it.javaClass.simpleName})") }
        return LocalResult("") // the music itself is the answer
    }

    private fun torch(on: Boolean): LocalResult {
        val camera = context.getSystemService(CameraManager::class.java)
            ?: return LocalResult("Flashlight service is unavailable.")
        val flashIds = runCatching {
            camera.cameraIdList.filter {
                camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrElse {
            Diag.w("local: cameraIdList failed (${it.javaClass.simpleName})")
            return LocalResult("The camera is unavailable, so the flashlight can't change.")
        }
        val id = flashIds.firstOrNull {
            camera.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: flashIds.firstOrNull() ?: return LocalResult("This phone has no flashlight.")
        return runCatching {
            camera.setTorchMode(id, on)
            Diag.i("local: torch=$on (camera=$id)")
            LocalResult(if (on) "Flashlight on." else "Flashlight off.")
        }.getOrElse {
            Diag.w("local: torch=$on failed (${it.javaClass.simpleName})")
            LocalResult("The camera is busy, so the flashlight can't change.")
        }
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
        if (!canOpenApps()) {
            Diag.i("local: clock handOff (background without overlay/accessibility)")
            return LocalResult("", handOff = true)
        }
        val directIntent = Intent(intent).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (start(directIntent)) {
            Diag.i("local: clock ${intent.action} started")
            return LocalResult(done)
        }
        // Fallback: some OEM Clock apps reject EXTRA_SKIP_UI; retry with Clock UI open.
        val uiIntent = Intent(intent).apply { removeExtra(AlarmClock.EXTRA_SKIP_UI) }
        if (start(uiIntent)) {
            Diag.i("local: clock ${intent.action} opened with UI fallback")
            return LocalResult(done)
        }
        Diag.w("local: clock ${intent.action} rejected by Clock app")
        return LocalResult("The Clock app didn't accept it.")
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

    private fun apps(name: String): List<InstalledApp> = AppTools.findMatchingApps(context, name)

    private fun openApp(name: String): LocalResult {
        val pm = context.packageManager
        val matches = apps(name)
        // Several matches need a question, and opening from the background needs phone control or foreground screen.
        if (matches.size != 1 || !canOpenApps()) {
            return if (matches.isEmpty()) LocalResult("I couldn't find an app called $name.") else LocalResult("", handOff = true)
        }
        val app = matches.single()
        val intent = pm.getLaunchIntentForPackage(app.packageName) ?: run {
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
            pm.queryIntentActivities(query, 0).firstOrNull()?.activityInfo?.let { info ->
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(info.packageName, info.name)
            }
        } ?: return LocalResult("${app.label} can't be opened from outside.")
        return if (start(intent)) {
            Diag.i("local: opened app ${app.packageName}")
            LocalResult("")
        } else {
            LocalResult("${app.label} didn't open.")
        }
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
        return LocalResult("Google Maps mein $destination ki direction laga di hai. Small window ke liye Home button dabayein ya Accessibility permission on karein.")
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
            is IncomingMonitor.CallOutcome.Done -> {
                if (accept) {
                    app.shilex.android.assistant.VoiceSession.get(context).setInActiveCall(true)
                    LocalResult(outcome.message, silent = true)
                } else {
                    LocalResult(outcome.message)
                }
            }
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
            return LocalResult(
                IncomingFormatter.readMessageText(
                    sender = entry.sender,
                    app = entry.app,
                    text = entry.text,
                    isCode = entry.isCode,
                    eventType = entry.eventType,
                ),
            )
        }
        val seen = NotificationWatch.since(System.currentTimeMillis() - 3 * 60 * 60 * 1000L)
            .lastOrNull { it.packageName != context.packageName && it.packageName !in setOf("android", "com.android.systemui") && (it.title.isNotBlank() || it.text.isNotBlank()) }
            ?: return LocalResult("Abhi koi naya notification ya message nahi mila hai.")
        val classified = app.shilex.android.notify.NotificationClassifier.classify(seen)
        val kind = app.shilex.android.notify.Triage.classify(seen).kind
        return LocalResult(
            app.shilex.android.notify.NotificationClassifier.readAloud(
                type = classified.type,
                actor = classified.actor,
                app = seen.app,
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
        if (!BusyCallManager.CALL_AI_TALK_ENABLED) {
            app.shilex.android.data.Settings(context).busyCallMode = false
            return LocalResult("Call pe AI baat karne wala feature abhi band hai. Call answer karne par main chup rahunga.")
        }
        app.shilex.android.data.Settings(context).busyCallMode = on
        return if (on) {
            LocalResult("Busy call assistant mode on kar diya hai. Jab bhi call aayega, boliye call utha ke baat karo.")
        } else {
            LocalResult("Busy call assistant mode band kar diya hai.")
        }
    }

    private fun handleBusyCall(): LocalResult =
        when (val outcome = BusyCallManager.handleCall(context, answerFirst = true)) {
            is IncomingMonitor.CallOutcome.Done -> {
                if (!BusyCallManager.CALL_AI_TALK_ENABLED) {
                    app.shilex.android.assistant.VoiceSession.get(context).setInActiveCall(true)
                }
                LocalResult(outcome.message, silent = true)
            }
            is IncomingMonitor.CallOutcome.NeedsPermission -> LocalResult(
                "Call control ke liye Settings mein Phone permission allow karein.",
            )
            is IncomingMonitor.CallOutcome.Failed -> LocalResult(outcome.message)
        }

    // Android lets apps open other apps when visible on screen, OR via Accessibility / Overlay from background.
    private fun canOpenApps() =
        app.shilex.android.orb.FloatingOrb.appVisible ||
            ControlService.instance != null ||
            Settings.canDrawOverlays(context)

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
