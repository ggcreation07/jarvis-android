package app.shilex.android

import android.app.Application
import android.content.IntentFilter
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.shilex.android.notify.PhoneStateReceiver
import app.shilex.android.orb.FloatingOrb

/**
 * Starts the diagnostic log file before any screen, service or receiver runs, and brings the
 * floating orb back whenever the process starts (after an update, a kill or a reboot, Android
 * restarts phone control and notification access, which starts the process).
 */
class App : Application() {
    private val phoneStateReceiver = PhoneStateReceiver()

    override fun onCreate() {
        super.onCreate()
        val unlocked = runCatching {
            getSystemService(android.os.UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)
        if (!unlocked) {
            // Avoid crashing on credential-encrypted storage if an OEM starts the process pre-unlock.
            return
        }
        runCatching { Diag.start(DiagFile(filesDir)) }
        runCatching { app.shilex.android.assistant.LatencyTracker.init(filesDir) }
        runCatching { FloatingOrb.sync(this) }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                phoneStateReceiver,
                IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
        // Ads and billing (Play build) and statistics: failures here never stop anything else.
        runCatching { app.shilex.android.store.Store.start(this) }
        runCatching { app.shilex.android.data.UsageStats.applyConsent(this) }
    }
}
