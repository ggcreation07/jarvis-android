package app.shilex.android.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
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
    private const val KEY_ASKED_RUNTIME = "asked_runtime_permissions"

    private val _permanentlyDenied = MutableStateFlow<List<String>>(emptyList())
    val permanentlyDenied: StateFlow<List<String>> = _permanentlyDenied.asStateFlow()

    /** All normal runtime permissions for this build and Android API level. */
    fun runtimePermissions(
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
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

    fun grantedRuntimePermissions(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
    ): Set<String> = runtimePermissions(sdkInt, includeSms).filter {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }.toSet()

    fun missingRuntimePermissions(
        grantedSet: Set<String>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        includeSms: Boolean = smsAllowedInBuild(),
    ): List<String> = runtimePermissions(sdkInt, includeSms).filterNot { it in grantedSet }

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

    fun hasAskedRuntime(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ASKED_RUNTIME, false)

    fun markAskedRuntime(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ASKED_RUNTIME, true)
            .apply()
    }

    /** Computes and publishes permanently denied runtime permissions (never blocks the UI). */
    fun refreshPermanentlyDenied(activity: Activity): List<String> {
        val missing = missingRuntimePermissions(activity)
        val deniedForever = if (!hasAskedRuntime(activity) || missing.isEmpty()) {
            emptyList()
        } else {
            missing.filter { perm ->
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
        }
        _permanentlyDenied.value = deniedForever
        return deniedForever
    }

    /**
     * Returns only missing runtime permissions that can still show a system Allow/Deny popup.
     * Avoids re-launching permanently denied ones endlessly on every app open.
     */
    fun requestableRuntimePermissions(activity: Activity): List<String> {
        val missing = missingRuntimePermissions(activity)
        if (!hasAskedRuntime(activity)) return missing
        return missing.filter { perm ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }
    }

    // ---- Special permission checks ----

    fun isNotificationListenerEnabled(context: Context): Boolean =
        NotificationWatch.allowed(context)

    fun isOverlayEnabled(context: Context): Boolean =
        FloatingOrb.allowed(context)

    fun isBatteryUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true

    // ---- Special settings redirect helpers ----

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startSafely(context, intent) { openAppInfo(context) }
    }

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
}
