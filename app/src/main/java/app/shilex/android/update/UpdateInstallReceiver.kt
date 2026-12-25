package app.shilex.android.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.shilex.android.Diag

/**
 * Receives official Android [PackageInstaller] session callbacks so user confirmation prompts,
 * compatibility failures (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`), and cancellations are handled honestly.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        Diag.i("updater: packageInstaller status=$status msg=${Diag.clean(rawMsg)}")

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                        .onSuccess {
                            UpdateCoordinator.onInstallerPromptOpened()
                        }
                        .onFailure { err ->
                            UpdateCoordinator.onInstallFailure("Could not open Android installer: ${err.message}")
                        }
                } else {
                    UpdateCoordinator.onInstallFailure("Android installer confirmation intent was missing.")
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                UpdateCoordinator.onInstallCompleted()
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                UpdateCoordinator.onInstallCancelled()
            }

            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            -> {
                val detail = rawMsg.ifBlank { "Signing certificate or package signature does not match the installed app." }
                UpdateCoordinator.onInstallFailure("Update compatibility error: $detail")
            }

            else -> {
                val detail = rawMsg.ifBlank { "Android package installer failed (code $status)." }
                UpdateCoordinator.onInstallFailure(detail)
            }
        }
    }
}
