package app.shilex.android.permissions

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.shilex.android.BuildConfig
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.orb.FloatingOrb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Centralized manager for:
 * - Normal runtime permissions requested immediately via RequestMultiplePermissions in MainActivity.
 * - Permanently denied detection (for the small non-blocking App Info shortcut).
 * - Special permissions that have no system Allow/Deny pop-up and require a Settings redirect.
 */
object PermissionManager {
    private const val PREFS_NAME = "jarvis_permissions"
    private const val KEY_DENIAL_COUNT_PREFIX = "denials_"
    private const val KEY_SAW_RATIONALE_PREFIX = "saw_rationale_"

    internal data class PermissionDecisionState(
        val explicitDenials: Int = 0,
        val sawRationale: Boolean = false,
    )

    private val _permanentlyDenied = MutableStateFlow<List<String>>(emptyList())
    val permanentlyDenied: StateFlow<List<String>> = _permanentlyDenied.asStateFlow()

    /** All normal runtime permissions for this build and Android API level. */
    fun runtimePermissions(
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
        includeMedia: Boolean = mediaAllowedInBuild(),
    ): List<String> = buildList {
        // Mic / Audio
        add(Manifest.permission.RECORD_AUDIO)
        // Camera (silent front/back visual look)
        add(Manifest.permission.CAMERA)
        // Call
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        // Contacts
        add(Manifest.permission.READ_CONTACTS)
        // Calendar
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.WRITE_CALENDAR)
        // Unified Media access (Music & Audio + Photos & Videos)
        if (includeMedia) {
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        // SMS (only when allowed by the build, i.e. non-Play builds)
        if (includeSms) {
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.READ_SMS)
        }
        // Notifications (Android 13+)
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Foreground Location
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun smsAllowedInBuild(): Boolean = !BuildConfig.STORE.equals("play", ignoreCase = true)

    fun mediaAllowedInBuild(): Boolean = !BuildConfig.STORE.equals("play", ignoreCase = true)

    fun grantedRuntimePermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
        includeMedia: Boolean = mediaAllowedInBuild(),
    ): Set<String> {
        val visualUserSelected = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED
        return runtimePermissions(sdkInt, includeSms, includeMedia).filter { perm ->
            val direct = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            val partialVisual = visualUserSelected &&
                (perm == Manifest.permission.READ_MEDIA_IMAGES || perm == Manifest.permission.READ_MEDIA_VIDEO)
            direct || partialVisual
        }.toSet()
    }

    fun missingRuntimePermissions(
        grantedSet: Set<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
        includeMedia: Boolean = mediaAllowedInBuild(),
    ): List<String> {
        val partialVisual = sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED in grantedSet
        return runtimePermissions(sdkInt, includeSms, includeMedia).filterNot { perm ->
            perm in grantedSet ||
                (partialVisual && (perm == Manifest.permission.READ_MEDIA_IMAGES || perm == Manifest.permission.READ_MEDIA_VIDEO))
        }
    }

    fun missingRuntimePermissions(context: Context): List<String> =
        missingRuntimePermissions(grantedRuntimePermissions(context))

    /** Human-readable group labels for compact status messages. */
    fun shortLabel(permission: String): String = when (permission) {
        Manifest.permission.RECORD_AUDIO -> "Mic"
        Manifest.permission.CAMERA -> "Camera"
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.ANSWER_PHONE_CALLS,
        -> "Phone"
        Manifest.permission.READ_CONTACTS -> "Contacts"
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
        -> "Calendar"
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_AUDIO,
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        -> "Media"
        Manifest.permission.SEND_SMS,
        Manifest.permission.READ_SMS,
        -> "SMS"
        Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        -> "Location"
        else -> permission.substringAfterLast('.')
    }

    fun summarizedLabels(permissions: List<String>): String =
        permissions.map(::shortLabel).distinct().joinToString(", ")

    internal fun isPermanentlyDenied(
        state: PermissionDecisionState,
        rationale: Boolean,
    ): Boolean {
        if (rationale) return false
        return state.sawRationale || state.explicitDenials >= 2
    }

    internal fun applyPromptOutcome(
        results: Map<String, Boolean>,
        rationaleByPermission: Map<String, Boolean>,
        currentStates: Map<String, PermissionDecisionState>,
        abandoned: Boolean,
    ): Map<String, PermissionDecisionState> {
        val next = currentStates.toMutableMap()
        if (abandoned || results.isEmpty()) return next
        val allFalseWithoutPriorHistory = results.values.all { !it } &&
            results.keys.none { rationaleByPermission[it] == true } &&
            results.keys.none {
                val prev = currentStates[it]
                prev?.sawRationale == true || (prev?.explicitDenials ?: 0) >= 1
            }
        if (allFalseWithoutPriorHistory) return next
        results.forEach { (perm, granted) ->
            if (granted) {
                next.remove(perm)
            } else {
                val prev = currentStates[perm] ?: PermissionDecisionState()
                val rationale = rationaleByPermission[perm] == true
                next[perm] = PermissionDecisionState(
                    explicitDenials = (prev.explicitDenials + 1).coerceAtMost(10),
                    sawRationale = prev.sawRationale || rationale,
                )
            }
        }
        return next
    }

    private fun readDecisionStates(context: Context, permissions: Collection<String>): Map<String, PermissionDecisionState> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return permissions.associateWith { perm ->
            PermissionDecisionState(
                explicitDenials = prefs.getInt(KEY_DENIAL_COUNT_PREFIX + perm, 0),
                sawRationale = prefs.getBoolean(KEY_SAW_RATIONALE_PREFIX + perm, false),
            )
        }
    }

    private fun writeDecisionStates(
        context: Context,
        trackedPermissions: Collection<String>,
        updated: Map<String, PermissionDecisionState>,
    ) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        trackedPermissions.forEach { perm ->
            val state = updated[perm]
            if (state == null || (state.explicitDenials == 0 && !state.sawRationale)) {
                editor.remove(KEY_DENIAL_COUNT_PREFIX + perm)
                editor.remove(KEY_SAW_RATIONALE_PREFIX + perm)
            } else {
                editor.putInt(KEY_DENIAL_COUNT_PREFIX + perm, state.explicitDenials)
                editor.putBoolean(KEY_SAW_RATIONALE_PREFIX + perm, state.sawRationale)
            }
        }
        editor.apply()
    }

    /**
     * Records the result of an OS permission prompt.
     * If the user pressed Home or Back without choosing Allow/Deny ([abandoned] = true or empty results),
     * permissions remain requestable on the next launch.
     */
    fun recordPromptResult(
        activity: Activity,
        results: Map<String, Boolean>,
        abandoned: Boolean,
    ) {
        val keys = (results.keys + missingRuntimePermissions(activity)).distinct()
        val current = readDecisionStates(activity, keys)
        val rationaleByPerm = results.keys.associateWith { perm ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }
        val next = applyPromptOutcome(results, rationaleByPerm, current, abandoned)
        writeDecisionStates(activity, keys, next)
        refreshPermanentlyDenied(activity)
    }

    /** Computes and publishes permanently denied runtime permissions (never blocks the UI). */
    fun refreshPermanentlyDenied(activity: Activity): List<String> {
        val granted = grantedRuntimePermissions(activity)
        val missing = missingRuntimePermissions(granted)
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (granted.isNotEmpty()) {
            val editor = prefs.edit()
            granted.forEach { perm ->
                editor.remove(KEY_DENIAL_COUNT_PREFIX + perm)
                editor.remove(KEY_SAW_RATIONALE_PREFIX + perm)
            }
            editor.apply()
        }
        val states = readDecisionStates(activity, missing)
        val deniedForever = missing.filter { perm ->
            val rationale = ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            if (rationale && states[perm]?.sawRationale != true) {
                prefs.edit().putBoolean(KEY_SAW_RATIONALE_PREFIX + perm, true).apply()
            }
            isPermanentlyDenied(states[perm] ?: PermissionDecisionState(), rationale)
        }
        _permanentlyDenied.value = deniedForever
        return deniedForever
    }

    /**
     * Returns missing runtime permissions that can still show a system Allow/Deny popup.
     * Permissions skipped via Home/Back remain requestable until explicitly denied forever.
     */
    fun requestableRuntimePermissions(activity: Activity): List<String> {
        val missing = missingRuntimePermissions(activity)
        if (missing.isEmpty()) return emptyList()
        val states = readDecisionStates(activity, missing)
        return missing.filterNot { perm ->
            val rationale = ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            isPermanentlyDenied(states[perm] ?: PermissionDecisionState(), rationale)
        }
    }

    // ---- Special permission checks ----

    fun isNotificationListenerEnabled(context: Context): Boolean =
        NotificationWatch.allowed(context)

    fun isOverlayEnabled(context: Context): Boolean =
        FloatingOrb.allowed(context)

    fun isBatteryUnrestricted(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true
    }.getOrDefault(false)

    /**
     * Android 11+ (API 30+) "Pause app activity if unused" / auto-revoke exemption.
     * Even when Battery is Unrestricted, Android 11–15 can hibernate the app and strip
     * Accessibility/permissions unless this setting is turned OFF.
     */
    fun isAutoRevokeExempt(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AutoRevokeApi30.isExempt(context)
        } else {
            true
        }

    fun isDefaultAssistant(context: Context): Boolean {
        val roleHeld = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && RoleApi29.isAssistantHeld(context)
        val assistantVal = runCatching { Settings.Secure.getString(context.contentResolver, "assistant") }.getOrNull()
        val voiceVal = runCatching { Settings.Secure.getString(context.contentResolver, "voice_interaction_service") }.getOrNull()
        return isAssistantComponentActive(
            packageName = context.packageName,
            roleHeld = roleHeld,
            assistantSetting = assistantVal,
            voiceInteractionSetting = voiceVal,
        )
    }

    /** Safely unwraps [android.content.ContextWrapper] layers to locate the hosting [Activity]. */
    fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is android.content.ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /**
     * Builds the system RoleManager consent intent on Android 10+ when available and resolvable.
     * Note: Some OEM ROMs (MIUI/HyperOS, ColorOS, Realme, Vivo) expose `ROLE_ASSISTANT` as available
     * yet immediately auto-cancel the dialog, so callers should also check [shouldFallbackAfterRoleResult].
     */
    fun createDefaultAssistantIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val intent = RoleApi29.createAssistantRoleIntent(context) ?: return null
        return intent.takeIf { it.resolveActivity(context.packageManager) != null }
    }

    /**
     * Returns true when a RoleManager launch returned immediately without actually setting Jarvis
     * as default (typical of OEMs that silently cancel or swallow the `ROLE_ASSISTANT` dialog).
     */
    internal fun shouldFallbackAfterRoleResult(
        isDefaultNow: Boolean,
        resultCode: Int,
        elapsedMs: Long,
    ): Boolean = !isDefaultNow && resultCode == Activity.RESULT_CANCELED && elapsedMs in 0L..900L

    /** Ordered list of Android Settings intents for choosing the Default Digital Assistant across OEMs. */
    internal fun defaultAssistantFallbackActions(): List<String> = listOf(
        Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        Settings.ACTION_VOICE_INPUT_SETTINGS,
        Settings.ACTION_SETTINGS,
    )

    internal fun parseAssistantPackage(componentOrPkg: String?): String {
        val raw = componentOrPkg?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val slash = raw.indexOf('/')
        return if (slash > 0) raw.substring(0, slash).trim() else raw
    }

    /**
     * Truthfully checks if [packageName] is currently active as the system digital assistant.
     * Prevents reporting true when an OEM ROM silently resets `voice_interaction_service` back
     * to Google Assistant while leaving a stale `assistant` value or role cache behind.
     */
    internal fun isAssistantComponentActive(
        packageName: String,
        roleHeld: Boolean,
        assistantSetting: String?,
        voiceInteractionSetting: String?,
    ): Boolean {
        val voicePkg = parseAssistantPackage(voiceInteractionSetting)
        val assistantPkg = parseAssistantPackage(assistantSetting)
        if (voicePkg == packageName) return true
        if (voicePkg.isNotEmpty()) return false
        return roleHeld || assistantPkg == packageName
    }

    /** Known OEM autostart / background-protection settings screens (verified before showing any button). */
    internal fun autoStartComponents(): List<Pair<String, String>> = listOf(
        // Xiaomi / Redmi / POCO (MIUI & HyperOS)
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        // Oppo / Realme / OnePlus (ColorOS & OxygenOS)
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        // Vivo / iQOO (FuntouchOS & OriginOS)
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        // Huawei / Honor
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
        // Samsung OneUI
        "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity",
        "com.samsung.android.sm_cn" to "com.samsung.android.sm.ui.ram.AutoRunActivity",
        // Tecno / Infinix / Itel
        "com.transsion.phonemanager" to "com.itel.autobootmanager.activity.AutoBootMgrActivity",
    )

    // ---- Special settings redirect helpers ----

    /** Stops active mic/voice sessions and overlays so Android doesn't block Accessibility toggles. */
    fun releaseForSystemSettings(context: Context) {
        val appCtx = context.applicationContext
        runCatching { app.shilex.android.assistant.VoiceSession.get(appCtx).stop("opening accessibility settings") }
        runCatching { app.shilex.android.local.LocalTurn.get(appCtx).stop() }
        runCatching { FloatingOrb.dismiss(appCtx) }
        runCatching { app.shilex.android.control.ControlService.instance?.overlay?.hideAll() }
        runCatching { app.shilex.android.control.ControlService.instance?.indicator?.hide() }
    }

    fun openAccessibilitySettings(context: Context) {
        releaseForSystemSettings(context)
        val appCtx = context.applicationContext
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
            { startSafely(appCtx, intent) { openAppInfo(appCtx) } },
            SETTINGS_LAUNCH_DELAY_MS,
        )
    }

    private const val SETTINGS_LAUNCH_DELAY_MS = 300L

    fun openNotificationListenerSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startSafely(context, intent) { openAppInfo(context) }
    }

    fun openOverlaySettings(context: Context) {
        val targeted = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startSafely(context, targeted) {
            startSafely(context, fallback) { openAppInfo(context) }
        }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startSafely(context, intent) { openAppInfo(context) }
        val appName = app.shilex.android.Branding.ASSISTANT_NAME
        runCatching {
            android.widget.Toast.makeText(
                context.applicationContext,
                "$appName → Battery → Unrestricted select karo",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun resolveAutoStartIntent(context: Context): Intent? {
        val pm = context.packageManager ?: return null
        for ((pkg, cls) in autoStartComponents()) {
            val intent = Intent().apply {
                component = android.content.ComponentName(pkg, cls)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { pm.resolveActivity(intent, 0) != null }.getOrDefault(false)) {
                return intent
            }
        }
        return null
    }

    fun hasAutoStartSettings(context: Context): Boolean = resolveAutoStartIntent(context) != null

    fun openAutoStartSettings(context: Context) {
        val intent = resolveAutoStartIntent(context)
        if (intent != null) {
            startSafely(context, intent) { openAppInfo(context) }
            val appName = app.shilex.android.Branding.ASSISTANT_NAME
            runCatching {
                android.widget.Toast.makeText(
                    context.applicationContext,
                    "Autostart / Background running me $appName ON rakho",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        } else {
            openAppInfo(context)
        }
    }

    fun openAutoRevokeSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = AutoRevokeApi30.createSettingsIntent(context)
            startSafely(context, intent) { openAppInfo(context) }
        } else {
            openAppInfo(context)
        }
    }

    /**
     * Reliably opens Android's Default Digital Assistant / Default Apps settings across stock Android,
     * Samsung OneUI, Xiaomi MIUI/HyperOS, Oppo/Realme ColorOS, Vivo FuntouchOS, and OnePlus OxygenOS.
     */
    fun openDefaultAssistantFallback(context: Context, showGuidanceToast: Boolean = true) {
        val host = findActivity(context) ?: context
        val isActivity = host is Activity
        val actions = defaultAssistantFallbackActions()
        var opened = false
        for (action in actions) {
            val intent = Intent(action).apply {
                if (!isActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { host.startActivity(intent) }.isSuccess) {
                opened = true
                break
            }
        }
        if (!opened) {
            openAppInfo(host)
        }
        if (showGuidanceToast) {
            val appName = app.shilex.android.Branding.ASSISTANT_NAME
            runCatching {
                android.widget.Toast.makeText(
                    context.applicationContext,
                    "Default digital assistant app me $appName select karo",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun openAppInfo(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private fun startSafely(context: Context, intent: Intent, onFailure: () -> Unit) {
        runCatching { context.startActivity(intent) }.onFailure { onFailure() }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object RoleApi29 {
        fun isAssistantHeld(context: Context): Boolean = runCatching {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        }.getOrDefault(false)

        fun createAssistantRoleIntent(context: Context): Intent? = runCatching {
            context.getSystemService(RoleManager::class.java)
                ?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }
                ?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object AutoRevokeApi30 {
        fun isExempt(context: Context): Boolean = runCatching {
            context.packageManager.isAutoRevokeWhitelisted
        }.getOrDefault(false)

        fun createSettingsIntent(context: Context): Intent = Intent(
            Intent.ACTION_AUTO_REVOKE_PERMISSIONS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
