package app.shilex.android.update

import android.content.Context
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class UpdatePhase {
    Idle,
    Checking,
    UpToDate,
    Available,
    Downloading,
    ReadyToInstall,
    Installing,
    NeedsInstallPermission,
    MissingSource,
    Error,
}

data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.Idle,
    val currentVersionName: String = "",
    val currentVersionCode: Long = 0L,
    val release: AppUpdater.RemoteRelease? = null,
    val downloadedApk: File? = null,
    val progressPct: Int = 0,
    val message: String = "",
    val popupVisible: Boolean = false,
    val certMismatch: Boolean = false,
) {
    val hasUpdateBadge: Boolean
        get() = phase == UpdatePhase.Available ||
            phase == UpdatePhase.Downloading ||
            phase == UpdatePhase.ReadyToInstall ||
            phase == UpdatePhase.Installing ||
            phase == UpdatePhase.NeedsInstallPermission

    val actionLabel: String?
        get() = when (phase) {
            UpdatePhase.Available -> "Update"
            UpdatePhase.ReadyToInstall -> "Install"
            UpdatePhase.NeedsInstallPermission -> "Allow & Install"
            else -> null
        }

    val isBusy: Boolean
        get() = phase == UpdatePhase.Checking ||
            phase == UpdatePhase.Downloading ||
            phase == UpdatePhase.Installing

    val canCancelDownload: Boolean
        get() = phase == UpdatePhase.Downloading
}

/** Pure foreground re-check throttling decision for JVM testing. */
internal object UpdateSchedule {
    fun shouldCheckForeground(lastCheckedElapsedMs: Long, nowElapsedMs: Long, intervalMs: Long): Boolean =
        lastCheckedElapsedMs <= 0L || (nowElapsedMs - lastCheckedElapsedMs) >= intervalMs
}

/**
 * Coordinates launch/foreground OTA checks, Home arrow checks, APK download, signing verification,
 * and official [android.content.pm.PackageInstaller] state across Home and Settings.
 */
object UpdateCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile private var autoCheckedThisLaunch = false
    @Volatile private var lastCheckElapsedMs = 0L
    @Volatile private var downloadJob: Job? = null

    /** Pure transition used when the user cancels an active APK download. */
    internal fun reduceOnDownloadCancelled(current: UpdateUiState): UpdateUiState {
        if (current.phase != UpdatePhase.Downloading) return current
        return current.copy(
            phase = UpdatePhase.Available,
            downloadedApk = null,
            progressPct = 0,
            message = "Download cancelled. Tap Update to download again.",
        )
    }

    /** Runs silently once per app launch; shows the popup only if a newer versionCode exists. */
    fun autoCheckOnOpen(context: Context) {
        if (autoCheckedThisLaunch) return
        autoCheckedThisLaunch = true
        lastCheckElapsedMs = SystemClock.elapsedRealtime()
        runCheck(context.applicationContext, showPopupAlways = false, silentWhenOfflineOrError = true)
    }

    /** Re-checks quietly when returning to foreground after [UpdateConfig.FOREGROUND_CHECK_INTERVAL_MS]. */
    fun checkOnForegroundIfDue(context: Context) {
        val current = _state.value
        if (current.isBusy || current.hasUpdateBadge) return
        val now = SystemClock.elapsedRealtime()
        if (!UpdateSchedule.shouldCheckForeground(lastCheckElapsedMs, now, UpdateConfig.FOREGROUND_CHECK_INTERVAL_MS)) {
            return
        }
        lastCheckElapsedMs = now
        runCheck(context.applicationContext, showPopupAlways = false, silentWhenOfflineOrError = true)
    }

    /** Called when the user taps the Home screen up-arrow button. */
    fun openAndCheck(context: Context) {
        val appCtx = context.applicationContext
        val current = _state.value
        if (current.hasUpdateBadge || current.isBusy) {
            _state.update { it.copy(popupVisible = true) }
            return
        }
        _state.update { it.copy(popupVisible = true) }
        lastCheckElapsedMs = SystemClock.elapsedRealtime()
        runCheck(appCtx, showPopupAlways = true, silentWhenOfflineOrError = false)
    }

    /** Manual check from Settings or retry action. */
    fun recheck(context: Context, showPopup: Boolean = false) {
        lastCheckElapsedMs = SystemClock.elapsedRealtime()
        runCheck(
            appCtx = context.applicationContext,
            showPopupAlways = showPopup,
            silentWhenOfflineOrError = false,
        )
    }

    /** Hides the update popup without cancelling downloads or clearing the arrow badge. */
    fun dismissPopup() {
        _state.update { it.copy(popupVisible = false) }
    }

    /** Updates permission state when returning from Android's "Install unknown apps" screen. */
    fun onResume(context: Context) {
        val appCtx = context.applicationContext
        val current = _state.value
        if (current.phase == UpdatePhase.NeedsInstallPermission &&
            current.downloadedApk != null &&
            AppUpdater.canInstallPackages(appCtx)
        ) {
            _state.update {
                it.copy(
                    phase = UpdatePhase.ReadyToInstall,
                    message = "Permission granted! Tap Install to update.",
                )
            }
        }
    }

    /** Downloads the available APK, verifies signing & SHA-256, and starts Android's installer. */
    fun triggerPrimaryAction(context: Context) {
        val appCtx = context.applicationContext
        val current = _state.value
        when (current.phase) {
            UpdatePhase.ReadyToInstall,
            UpdatePhase.NeedsInstallPermission,
            -> {
                val apk = current.downloadedApk ?: return
                installApk(appCtx, apk, current.release)
            }
            UpdatePhase.Available -> {
                val rel = current.release ?: return
                downloadJob?.cancel()
                _state.update {
                    it.copy(
                        phase = UpdatePhase.Downloading,
                        downloadedApk = null,
                        progressPct = 0,
                        message = "Downloading v${rel.versionName}…",
                    )
                }
                val job = scope.launch {
                    AppUpdater.downloadApk(appCtx, rel) { pct ->
                        _state.update { state ->
                            if (state.phase == UpdatePhase.Downloading) {
                                state.copy(
                                    progressPct = pct,
                                    message = "Downloading v${rel.versionName}… $pct%",
                                )
                            } else {
                                state
                            }
                        }
                    }.onSuccess { file ->
                        if (!isActive || _state.value.phase != UpdatePhase.Downloading) {
                            return@onSuccess
                        }
                        _state.update {
                            it.copy(
                                downloadedApk = file,
                                progressPct = 100,
                            )
                        }
                        installApk(appCtx, file, rel)
                    }.onFailure { err ->
                        if (!isActive || _state.value.phase != UpdatePhase.Downloading) {
                            return@onFailure
                        }
                        val isCertMismatch = (err as? AppUpdater.UpdateIncompatibleException)?.certMismatch == true
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.Error,
                                message = err.message ?: "Download failed.",
                                downloadedApk = null,
                                certMismatch = isCertMismatch,
                            )
                        }
                    }
                }
                downloadJob = job
                job.invokeOnCompletion {
                    if (downloadJob === job) downloadJob = null
                }
            }
            else -> Unit
        }
    }

    /** Cancels an active APK download, removes partial files, and returns to Available state. */
    fun cancelDownload(context: Context) {
        if (_state.value.phase != UpdatePhase.Downloading) return
        val appCtx = context.applicationContext
        val generation = AppUpdater.currentDownloadGeneration()
        _state.update(::reduceOnDownloadCancelled)
        downloadJob?.cancel()
        downloadJob = null
        scope.launch(Dispatchers.IO) {
            AppUpdater.cancelActiveDownload(appCtx, expectedGeneration = generation)
        }
    }

    internal fun onInstallerPromptOpened() {
        _state.update {
            if (it.phase == UpdatePhase.Installing) {
                it.copy(
                    phase = UpdatePhase.ReadyToInstall,
                    message = "Confirm Update in the Android installer prompt to finish.",
                )
            } else {
                it
            }
        }
    }

    internal fun onInstallCompleted() {
        _state.update {
            it.copy(
                phase = UpdatePhase.UpToDate,
                release = null,
                downloadedApk = null,
                progressPct = 100,
                message = "Latest Version Installed.",
            )
        }
    }

    internal fun onInstallCancelled() {
        _state.update {
            it.copy(
                phase = UpdatePhase.ReadyToInstall,
                message = "Installation was cancelled. Tap Install when ready.",
            )
        }
    }

    internal fun onInstallFailure(message: String) {
        _state.update {
            it.copy(
                phase = UpdatePhase.Error,
                message = message,
                popupVisible = true,
            )
        }
    }

    private fun installApk(appCtx: Context, apk: File, release: AppUpdater.RemoteRelease?) {
        when (val res = AppUpdater.launchApkInstall(appCtx, apk, release)) {
            is AppUpdater.InstallResult.AwaitingConfirmation -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.Installing,
                        message = "Preparing Android installer… confirm when prompted.",
                    )
                }
            }
            is AppUpdater.InstallResult.Launched -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ReadyToInstall,
                        message = "Installer opened. Tap Update to install over the current app.",
                    )
                }
            }
            is AppUpdater.InstallResult.NeedsUnknownSourcesPermission -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.NeedsInstallPermission,
                        message = "Allow \"Install unknown apps\", then return and tap Install.",
                    )
                }
                AppUpdater.openUnknownAppSourcesSettings(appCtx)
            }
            is AppUpdater.InstallResult.Error -> {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.Error,
                        message = res.message,
                        downloadedApk = if (res.incompatible) null else it.downloadedApk,
                        certMismatch = res.certMismatch,
                    )
                }
            }
        }
    }

    private fun runCheck(
        appCtx: Context,
        showPopupAlways: Boolean,
        silentWhenOfflineOrError: Boolean,
    ) {
        if (_state.value.isBusy) return
        val prevState = _state.value
        val verName = AppUpdater.currentVersionName(appCtx)
        val verCode = AppUpdater.currentVersionCode(appCtx)
        _state.update {
            it.copy(
                phase = UpdatePhase.Checking,
                currentVersionName = verName,
                currentVersionCode = verCode,
                release = null,
                downloadedApk = null,
                progressPct = 0,
                message = "Checking for updates…",
                popupVisible = showPopupAlways || it.popupVisible,
                certMismatch = false,
            )
        }
        scope.launch {
            when (val result = AppUpdater.checkForUpdate(appCtx)) {
                is AppUpdater.CheckResult.MissingSource -> {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.MissingSource,
                            message = "Updates are not configured for this build.",
                            popupVisible = showPopupAlways,
                        )
                    }
                }
                is AppUpdater.CheckResult.UpToDate -> {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.UpToDate,
                            currentVersionName = result.currentName,
                            currentVersionCode = result.currentCode,
                            message = "Latest Version Installed (v${result.currentName}, build ${result.currentCode}).",
                            popupVisible = showPopupAlways,
                        )
                    }
                }
                is AppUpdater.CheckResult.Available -> {
                    val mismatch = AppUpdater.checkManifestCertCompatibility(
                        installedCerts = AppUpdater.installedCertSha256Set(appCtx),
                        manifestCertSha256 = result.release.signingCertSha256,
                    )
                    if (mismatch != null) {
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.Error,
                                currentVersionName = result.currentName,
                                currentVersionCode = result.currentCode,
                                release = result.release,
                                downloadedApk = null,
                                progressPct = 0,
                                message = mismatch,
                                popupVisible = true,
                                certMismatch = true,
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.Available,
                                currentVersionName = result.currentName,
                                currentVersionCode = result.currentCode,
                                release = result.release,
                                message = result.release.releaseNotes.ifBlank { "A newer version of JARVIS is ready to install." },
                                popupVisible = true,
                                certMismatch = false,
                            )
                        }
                    }
                }
                is AppUpdater.CheckResult.Error -> {
                    if (silentWhenOfflineOrError) {
                        // Keep JARVIS completely unaffected when offline or on background transient errors.
                        _state.value = prevState.copy(popupVisible = false)
                    } else {
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.Error,
                                message = result.message,
                                popupVisible = showPopupAlways || it.popupVisible,
                            )
                        }
                    }
                }
            }
        }
    }
}
