package app.shilex.android.ui.vrm

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.assistant.Phase
import app.shilex.android.audio.SpeechSignal
import app.shilex.android.data.AssistantCategory
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeEmotion
import app.shilex.android.ui.AnimeTalkingAvatar
import app.shilex.android.ui.AvatarConfigRegistry
import app.shilex.android.ui.StageMotionStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class DevLabTab(val label: String) {
    Actions("Actions & Voice"),
    Camera("Camera & Light"),
    Face("Face & Springs"),
    Rig("Bones & Logs"),
}

/**
 * Hidden Developer Avatar Test Mode for on-device verification of Mina's real `f_cloud.vrm`
 * (Jade R6 Green, 43.17 MB) over Google Filament 1.75.0.
 *
 * Normal users never see this screen. Accessible only via Settings -> About (7-tap build row) or
 * Verified Developer Access.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun VrmDeveloperTestScreen(
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val appContext = remember(context) { context.applicationContext }
    val spec = remember { AnimeCharacterCatalog.resolve(AssistantCategory.Female, "f_cloud") }
    val visualTheme = remember(spec.id) { AvatarConfigRegistry.themeFor(spec) }
    val logEntries by VrmDiagnosticLog.entries.collectAsStateWithLifecycle()

    var resolution by remember { mutableStateOf<VrmAssetResolution?>(null) }
    var loadProgress by remember { mutableFloatStateOf(0f) }
    var loadStage by remember { mutableStateOf(VrmLoadStage.ValidatingHeader) }
    var runtimeStats by remember { mutableStateOf<VrmSceneRuntimeStats?>(null) }
    var renderTelemetry by remember { mutableStateOf<VrmRenderTelemetry?>(null) }
    var livePose by remember { mutableStateOf<VrmHumanoidPose?>(null) }
    var renderError by remember { mutableStateOf<String?>(null) }
    var diagnosticModeEnabled by remember { mutableStateOf(false) }
    var forceLowMemoryFallback by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var memorySnapshot by remember { mutableStateOf(VrmMemorySnapshot.capture(appContext)) }

    // Camera & Lighting controls
    var camPreset by remember { mutableStateOf(VrmCameraPreset.FullBody) }
    var camYaw by remember { mutableFloatStateOf(0f) }
    var camPitch by remember { mutableFloatStateOf(4f) }
    var camZoom by remember { mutableFloatStateOf(1.0f) }

    var lightPreset by remember { mutableStateOf(VrmLightingPreset.StudioNeutral) }
    var lightIntensity by remember { mutableFloatStateOf(1.0f) }
    var shadowsEnabled by remember { mutableStateOf(true) }

    // Animation & Voice Lip-Sync controls
    var selectedAction by remember { mutableStateOf<VrmActionMode?>(VrmActionMode.Idle) }
    var speechSimActive by remember { mutableStateOf(false) }
    var speechLevel by remember { mutableFloatStateOf(0.76f) }
    var forcedViseme by remember { mutableStateOf<VrmExpression?>(null) }
    var simClock by remember { mutableFloatStateOf(0f) }

    // Expressions, Blink, Gaze & SpringPhysics controls
    var forcedExpression by remember { mutableStateOf<VrmExpression?>(null) }
    var expressionWeight by remember { mutableFloatStateOf(0.95f) }
    var forceBlink by remember { mutableStateOf(false) }
    var forceBlinkL by remember { mutableStateOf(false) }
    var forceBlinkR by remember { mutableStateOf(false) }
    var gazeYaw by remember { mutableFloatStateOf(0f) }
    var gazePitch by remember { mutableFloatStateOf(0f) }
    var springEnabled by remember { mutableStateOf(true) }
    var springImpulseSerial by remember { mutableIntStateOf(0) }

    // Fingers & Individual Bone Inspector
    var leftFingerPose by remember { mutableStateOf<FingerPose?>(null) }
    var rightFingerPose by remember { mutableStateOf<FingerPose?>(null) }
    var inspectBone by remember { mutableStateOf<VrmBone?>(VrmBone.Head) }
    var inspectBoneDeg by remember { mutableFloatStateOf(0f) }

    var activeTab by remember { mutableStateOf(DevLabTab.Actions) }

    // Load & validate f_cloud.vrm asynchronously via AssetManager.open -> filesDir extraction.
    LaunchedEffect(reloadNonce) {
        resolution = null
        livePose = null
        renderError = null
        runtimeStats = null
        renderTelemetry = null
        loadProgress = 0.02f
        loadStage = VrmLoadStage.ValidatingHeader
        VrmDiagnosticLog.info("Developer Lab: resolving Mina VRM ('f_cloud', reload=$reloadNonce) via applicationContext...")
        val res = withContext(Dispatchers.IO) {
            VrmAssetRepository.loadAndValidate(appContext, "f_cloud")
        }
        resolution = res
        memorySnapshot = VrmMemorySnapshot.capture(appContext)
        if (res !is VrmAssetResolution.Available) {
            loadStage = VrmLoadStage.Failed
            val errMsg = when (res) {
                is VrmAssetResolution.MissingAsset ->
                    res.diagnosticDetail ?: "[${res.failedStage}] Missing asset at ${res.expectedPaths.joinToString()}"
                is VrmAssetResolution.InvalidAsset ->
                    "[${res.failedStage}] ${res.sourceLabel}: ${res.reason}"
                else -> "Unavailable"
            }
            VrmDiagnosticLog.error("Developer Lab asset load error for f_cloud: $errMsg")
            renderError = errMsg
        }
    }

    // Periodic memory telemetry refresh + simulated speech cadence generator.
    LaunchedEffect(speechSimActive, speechLevel, forcedViseme) {
        while (true) {
            delay(120L)
            memorySnapshot = VrmMemorySnapshot.capture(appContext)
            if (speechSimActive) {
                simClock += 0.12f
            }
        }
    }

    val simSpeechTuple = remember(speechSimActive, simClock, speechLevel, forcedViseme) {
        if (speechSimActive || forcedViseme != null) {
            val env = if (speechSimActive) {
                (speechLevel * (0.45f + 0.55f * (sin(simClock * 9.5f) * 0.5f + 0.5f))).coerceIn(0.08f, 1f)
            } else {
                speechLevel
            }
            val hint = forcedViseme?.presetName?.uppercase()
                ?: listOf("AA", "IH", "OU", "EE", "OH")[(simClock * 4.2f).toInt() % 5]
            SpeechSignal(
                hasLiveAudio = true,
                speakingEnvelope = env,
                syllablePulse = env,
                speakingRate = 1.1f,
                visemeHint = hint,
            )
        } else {
            SpeechSignal()
        }
    }

    val cameraOverride = remember(camPreset, camYaw, camPitch, camZoom) {
        VrmCameraOverride(
            preset = camPreset,
            orbitYawDeg = camYaw,
            orbitPitchDeg = camPitch,
            zoomMultiplier = camZoom,
        )
    }
    val lightingOverride = remember(lightPreset, lightIntensity, shadowsEnabled) {
        VrmLightingOverride(
            preset = lightPreset,
            intensityMultiplier = lightIntensity,
            shadowsEnabled = shadowsEnabled,
        )
    }
    val devOverride = remember(
        selectedAction,
        speechSimActive,
        speechLevel,
        forcedViseme,
        forcedExpression,
        expressionWeight,
        forceBlink,
        forceBlinkL,
        forceBlinkR,
        gazeYaw,
        gazePitch,
        springEnabled,
        springImpulseSerial,
        leftFingerPose,
        rightFingerPose,
        inspectBone,
        inspectBoneDeg,
    ) {
        VrmDevTestOverride(
            actionOverride = selectedAction,
            simulatedSpeechActive = speechSimActive,
            simulatedSpeechLevel = speechLevel,
            forcedViseme = forcedViseme,
            forcedExpression = forcedExpression,
            forcedExpressionWeight = expressionWeight,
            forceBlink = forceBlink,
            forceBlinkLeft = forceBlinkL,
            forceBlinkRight = forceBlinkR,
            gazeYawDeg = gazeYaw,
            gazePitchDeg = gazePitch,
            springPhysicsEnabled = springEnabled,
            springImpulseSerial = springImpulseSerial,
            leftFingerPoseOverride = leftFingerPose,
            rightFingerPoseOverride = rightFingerPose,
            inspectBone = inspectBone,
            inspectBoneDeg = inspectBoneDeg,
        )
    }

    val activeRes = (resolution as? VrmAssetResolution.Available)?.takeIf { renderError == null && !forceLowMemoryFallback }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("vrm_developer_test_screen"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("vrm_dev_back_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Developer Avatar Test")
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Developer Avatar Test Lab",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Mina (f_cloud.vrm · Jade R6 Green · ${loadStage.label})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = {
                        VrmDiagnosticLog.info("Manual reload requested")
                        reloadNonce++
                    },
                    modifier = Modifier.testTag("vrm_dev_reload_button"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Reload 3D VRM asset")
                }
            }

            // Live 3D Filament Stage + Drag/Pinch Orbit + Loading Progress + Telemetry Pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(272.dp)
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(visualTheme.gradientTop, visualTheme.gradientMid, visualTheme.gradientBottom),
                        ),
                    )
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            camYaw = (camYaw + pan.x * 0.35f).coerceIn(-180f, 180f)
                            camPitch = (camPitch - pan.y * 0.25f).coerceIn(-35f, 50f)
                            camZoom = (camZoom * zoom).coerceIn(0.55f, 2.2f)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (activeRes != null) {
                    FilamentVrmView(
                        assetData = activeRes,
                        spec = spec,
                        phase = if (speechSimActive || forcedViseme != null) Phase.Speaking else Phase.Off,
                        emotion = AnimeEmotion.Neutral,
                        signal = simSpeechTuple,
                        fallbackLevel = if (speechSimActive || forcedViseme != null) speechLevel else 0f,
                        latestUserMessage = "",
                        latestReply = "",
                        showFullBody = camPreset.showFullBody,
                        stageMotionStyle = StageMotionStyle.Calm,
                        cameraOverride = cameraOverride,
                        lightingOverride = lightingOverride,
                        devOverride = devOverride,
                        diagnosticMode = diagnosticModeEnabled,
                        forceLowMemoryFallback = forceLowMemoryFallback,
                        reloadKey = reloadNonce,
                        onLoadProgress = { pct, stage ->
                            loadProgress = pct
                            loadStage = stage
                        },
                        onRuntimeStats = { stats ->
                            runtimeStats = stats
                            memorySnapshot = stats.memoryAfterLoad
                        },
                        onRenderTelemetry = { telem -> renderTelemetry = telem },
                        onMotionPose = { pose -> livePose = pose },
                        onRenderError = { err ->
                            renderError = err
                            loadStage = VrmLoadStage.Fallback2D
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Graceful 2D fallback shown cleanly when low-mem simulation or GPU/load error triggers.
                    AnimeTalkingAvatar(
                        category = AssistantCategory.Female,
                        characterId = "f_cloud",
                        phase = if (speechSimActive || forcedViseme != null) Phase.Speaking else Phase.Off,
                        level = if (speechSimActive || forcedViseme != null) speechLevel else 0f,
                        speechSignal = simSpeechTuple,
                        showFullBody = camPreset.showFullBody,
                        allow3D = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // Top status pill
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .background(Color.Black.copy(alpha = 0.62f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(
                                when (loadStage) {
                                    VrmLoadStage.Ready -> Color(0xFF4ADE80)
                                    VrmLoadStage.Fallback2D, VrmLoadStage.Failed -> Color(0xFFFBBF24)
                                    else -> Color(0xFF60A5FA)
                                },
                                CircleShape,
                            ),
                    )
                    Text(
                        text = buildString {
                            append(loadStage.label)
                            livePose?.let {
                                append(" · ${it.activeAction.name} · ${it.activeMoodLabel} · ${it.activeVisemeLabel}")
                            }
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Quick FPS / Visible-mesh telemetry badge + RAM chip
                Surface(
                    color = Color.Black.copy(alpha = 0.54f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp),
                ) {
                    val fpsLabel = renderTelemetry?.let { t ->
                        " · ${t.fps.roundToInt()}fps (${t.visibleRenderableCount}/${t.renderableEntityCount})"
                    }.orEmpty()
                    Text(
                        text = "Drag/Pinch$fpsLabel · ${memorySnapshot.deviceAvailMb} MB",
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                // Developer Diagnostic Mode stage quick toggle
                FilterChip(
                    selected = diagnosticModeEnabled,
                    onClick = { diagnosticModeEnabled = !diagnosticModeEnabled },
                    label = {
                        Text(
                            text = if (diagnosticModeEnabled) "Diag ON" else "Diag",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .heightIn(min = 48.dp)
                        .testTag("vrm_dev_stage_diag_chip"),
                )

                // Loading progress bar while streaming/uploading 43.17 MB VRM
                androidx.compose.animation.AnimatedVisibility(
                    visible = loadStage != VrmLoadStage.Ready && loadStage != VrmLoadStage.Fallback2D && renderError == null,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "${loadStage.label} (${(loadProgress * 100f).roundToInt()}%)",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        LinearProgressIndicator(
                            progress = { loadProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().testTag("vrm_dev_load_progress"),
                        )
                    }
                }
            }

            // Error / Low-memory banner (if fallback active)
            if (renderError != null || forceLowMemoryFallback) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Text(
                        text = renderError ?: "Low-memory simulation active: 2D cutout fallback enabled safely.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    if (forceLowMemoryFallback) {
                        TextButton(onClick = { forceLowMemoryFallback = false }) { Text("Restore 3D") }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // 4-tab test deck
            SecondaryTabRow(
                selectedTabIndex = activeTab.ordinal,
                modifier = Modifier.fillMaxWidth(),
            ) {
                DevLabTab.entries.forEach { tab ->
                    Tab(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        modifier = Modifier.testTag("vrm_dev_tab_${tab.name.lowercase()}"),
                        text = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (activeTab) {
                    DevLabTab.Actions -> {
                        SectionTitle("Core & Locomotion Actions")
                        val primaryActions = listOf(
                            VrmActionMode.Walk,
                            VrmActionMode.Run,
                            VrmActionMode.TurnAround,
                            VrmActionMode.Wave,
                            VrmActionMode.Point,
                            VrmActionMode.Jump,
                            VrmActionMode.Sit,
                            VrmActionMode.Stand,
                            VrmActionMode.NodYes,
                            VrmActionMode.ShakeNo,
                            VrmActionMode.Idle,
                            VrmActionMode.Poise,
                            VrmActionMode.Catwalk,
                            VrmActionMode.HipHop,
                            VrmActionMode.CheekTouch,
                            VrmActionMode.Bow,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterChip(
                                selected = selectedAction == null,
                                onClick = { selectedAction = null },
                                label = { Text("Auto AI") },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("action_chip_auto"),
                            )
                            primaryActions.forEach { mode ->
                                FilterChip(
                                    selected = selectedAction == mode,
                                    onClick = { selectedAction = mode },
                                    label = { Text(mode.name) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("action_chip_${mode.name.lowercase()}"),
                                )
                            }
                        }

                        HorizontalDivider()
                        SectionTitle("Voice Lip-Sync & Viseme Tester")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Simulated Voice Speech Stream", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("Cycles Aa/Ih/Ou/Ee/Oh cadence through VrmExpressionSolver", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = speechSimActive,
                                onCheckedChange = { speechSimActive = it },
                                modifier = Modifier.testTag("vrm_dev_speech_sim_switch"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = forcedViseme == null,
                                onClick = { forcedViseme = null },
                                label = { Text("Auto Viseme") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            listOf(
                                VrmExpression.Aa,
                                VrmExpression.Ih,
                                VrmExpression.Ou,
                                VrmExpression.Ee,
                                VrmExpression.Oh,
                            ).forEach { vis ->
                                FilterChip(
                                    selected = forcedViseme == vis,
                                    onClick = { forcedViseme = vis },
                                    label = { Text("Viseme ${vis.presetName.uppercase()}") },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("viseme_chip_${vis.presetName}"),
                                )
                            }
                        }
                        SliderRow(
                            label = "Mouth articulation level",
                            valueText = "${(speechLevel * 100f).roundToInt()}%",
                            value = speechLevel,
                            range = 0f..1f,
                            onValueChange = { speechLevel = it },
                        )
                    }

                    DevLabTab.Camera -> {
                        SectionTitle("Camera Framing Presets")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            VrmCameraPreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = camPreset == preset,
                                    onClick = {
                                        camPreset = preset
                                        camYaw = preset.yawDeg
                                        camPitch = preset.pitchDeg
                                        camZoom = preset.zoom
                                    },
                                    label = { Text(preset.label) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("cam_preset_${preset.name.lowercase()}"),
                                )
                            }
                        }
                        SliderRow("Orbit Yaw", "${camYaw.roundToInt()}°", camYaw, -180f..180f) { camYaw = it }
                        SliderRow("Orbit Pitch", "${camPitch.roundToInt()}°", camPitch, -35f..50f) { camPitch = it }
                        SliderRow("Zoom", "%.2fx".format(Locale.US, camZoom), camZoom, 0.55f..2.2f) { camZoom = it }
                        OutlinedButton(
                            onClick = {
                                camPreset = VrmCameraPreset.FullBody
                                camYaw = 0f
                                camPitch = 4f
                                camZoom = 1.0f
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("vrm_dev_reset_camera"),
                        ) { Text("Reset Camera") }

                        HorizontalDivider()
                        SectionTitle("Studio Lighting Controls")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            VrmLightingPreset.entries.forEach { lp ->
                                FilterChip(
                                    selected = lightPreset == lp,
                                    onClick = { lightPreset = lp },
                                    label = { Text(lp.label) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("light_preset_${lp.name.lowercase()}"),
                                )
                            }
                        }
                        SliderRow("Light intensity", "%.2fx".format(Locale.US, lightIntensity), lightIntensity, 0.2f..2.2f) { lightIntensity = it }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Key directional shadows", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = shadowsEnabled, onCheckedChange = { shadowsEnabled = it })
                        }

                        HorizontalDivider()
                        SectionTitle("Developer Render Diagnostic Mode")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Bounding Box + RGB Axes + Opaque Test Light",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "Renders wireframe AABB, X/Y/Z origin axes, opaque slate backdrop & double-sided bright lighting to isolate camera vs geometry vs material/alpha issues.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = diagnosticModeEnabled,
                                onCheckedChange = { diagnosticModeEnabled = it },
                                modifier = Modifier.testTag("vrm_dev_diagnostic_mode_switch"),
                            )
                        }
                    }

                    DevLabTab.Face -> {
                        SectionTitle("VRM Facial Blendshape Tester")
                        val availMeta = (resolution as? VrmAssetResolution.Available)?.metadata
                        val exprMap = availMeta?.expressionBindings.orEmpty()
                        val mappedWithMorphs = VrmExpression.entries.count { exprMap[it]?.isNotEmpty() == true }
                        val totalMorphBinds = exprMap.values.sumOf { it.size }
                        Text(
                            text = if (availMeta != null) {
                                "Mapped: $mappedWithMorphs/${VrmExpression.entries.size} presets ($totalMorphBinds morph binds · ${availMeta.meshMorphTargetNames.size} mesh targets · ${availMeta.unmappedBlendShapeGroups.size} unmapped/ARKit groups)"
                            } else {
                                "Blendshape audit unavailable until VRM asset loads (${loadStage.label})."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterChip(
                                selected = forcedExpression == null,
                                onClick = { forcedExpression = null },
                                label = { Text("Auto Emotion") },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            listOf(
                                VrmExpression.Happy,
                                VrmExpression.Angry,
                                VrmExpression.Sad,
                                VrmExpression.Relaxed,
                                VrmExpression.Surprised,
                                VrmExpression.Neutral,
                            ).forEach { expr ->
                                val chipText = if (availMeta == null) {
                                    "${expr.name} (unloaded)"
                                } else {
                                    val count = exprMap[expr]?.size ?: 0
                                    val unit = if (count == 1) "bind" else "binds"
                                    "${expr.name} ($count $unit)"
                                }
                                FilterChip(
                                    selected = forcedExpression == expr,
                                    onClick = { forcedExpression = expr },
                                    label = { Text(chipText) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("expr_chip_${expr.name.lowercase()}"),
                                )
                            }
                        }
                        SliderRow("Expression Weight", "${(expressionWeight * 100).roundToInt()}%", expressionWeight, 0f..1f) { expressionWeight = it }

                        SectionTitle("Blink & Eye Gaze Verification")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = forceBlink, onClick = { forceBlink = !forceBlink }, label = { Text("Blink Both") }, modifier = Modifier.heightIn(min = 48.dp))
                            FilterChip(selected = forceBlinkL, onClick = { forceBlinkL = !forceBlinkL }, label = { Text("Wink Left") }, modifier = Modifier.heightIn(min = 48.dp))
                            FilterChip(selected = forceBlinkR, onClick = { forceBlinkR = !forceBlinkR }, label = { Text("Wink Right") }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                        SliderRow("Gaze Yaw (Look L/R)", "${gazeYaw.roundToInt()}°", gazeYaw, -18f..18f) { gazeYaw = it }
                        SliderRow("Gaze Pitch (Up/Down)", "${gazePitch.roundToInt()}°", gazePitch, -14f..14f) { gazePitch = it }

                        HorizontalDivider()
                        SectionTitle("SpringBone Secondary Physics (21 Strands)")
                        val springChains = (resolution as? VrmAssetResolution.Available)?.metadata?.springChains.orEmpty()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Enable SpringBone simulation", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "${springChains.size} chains (${springChains.sumOf { it.jointNodeIndices.size }} joints): Ears, Twintails, Fringe, Skirt",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = springEnabled, onCheckedChange = { springEnabled = it })
                        }
                        Button(
                            onClick = { springImpulseSerial++ },
                            enabled = springEnabled,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("vrm_dev_spring_impulse"),
                        ) {
                            Text("Trigger Hair & Skirt Physics Impulse")
                        }
                    }

                    DevLabTab.Rig -> {
                        SectionTitle("Individual Finger Articulation (30/30 Bones)")
                        Text("Left Hand Finger Pose", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(selected = leftFingerPose == null, onClick = { leftFingerPose = null }, label = { Text("Auto") }, modifier = Modifier.heightIn(min = 48.dp))
                            FingerPose.entries.forEach { fp ->
                                FilterChip(selected = leftFingerPose == fp, onClick = { leftFingerPose = fp }, label = { Text("L: ${fp.name}") }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                        Text("Right Hand Finger Pose", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(selected = rightFingerPose == null, onClick = { rightFingerPose = null }, label = { Text("Auto") }, modifier = Modifier.heightIn(min = 48.dp))
                            FingerPose.entries.forEach { fp ->
                                FilterChip(selected = rightFingerPose == fp, onClick = { rightFingerPose = fp }, label = { Text("R: ${fp.name}") }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }

                        HorizontalDivider()
                        SectionTitle("Single-Bone Axis Inspector")
                        val inspectCandidates = listOf(
                            VrmBone.Head,
                            VrmBone.Neck,
                            VrmBone.Spine,
                            VrmBone.Chest,
                            VrmBone.LeftUpperArm,
                            VrmBone.LeftLowerArm,
                            VrmBone.LeftHand,
                            VrmBone.RightUpperArm,
                            VrmBone.RightLowerArm,
                            VrmBone.RightHand,
                            VrmBone.RightIndexProximal,
                            VrmBone.LeftUpperLeg,
                            VrmBone.LeftLowerLeg,
                            VrmBone.LeftFoot,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            inspectCandidates.forEach { b ->
                                FilterChip(
                                    selected = inspectBone == b,
                                    onClick = { inspectBone = b },
                                    label = { Text(b.vrmName) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        SliderRow("Test bone angle (${inspectBone?.vrmName ?: "None"})", "${inspectBoneDeg.roundToInt()}°", inspectBoneDeg, -60f..60f) {
                            inspectBoneDeg = it
                        }

                        HorizontalDivider()
                        SectionTitle("Low-Memory Guard & Runtime Telemetry")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Simulate Low-Memory 2D Fallback", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("Verifies graceful fallback + zero OOM crash on low-RAM phones", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = forceLowMemoryFallback,
                                onCheckedChange = { forceLowMemoryFallback = it },
                                modifier = Modifier.testTag("vrm_dev_low_mem_switch"),
                            )
                        }

                        val meta = (resolution as? VrmAssetResolution.Available)?.metadata
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Runtime & Memory Audit", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(memorySnapshot.formatSummary(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                runtimeStats?.let { st ->
                                    Text(
                                        "Load: ${st.totalLoadMs} ms (IO ${st.ioStreamMs} ms · glTF ${st.gltfCreateMs} ms · GPU ${st.resourceUploadMs} ms)",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Bound: ${st.boundFilamentBones}/${st.mappedBones} bones · ${st.boundFingerBones}/30 fingers · ${st.boundSpringJoints}/${st.totalSpringJoints} springs · ${st.maxMorphTargetCount} morph targets",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    if (st.unboundBoneNames.isNotEmpty()) {
                                        Text(
                                            "Unbound in Filament: ${st.unboundBoneNames.joinToString()}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                } ?: Text(
                                    "Waiting for active Filament scene upload...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        ElevatedCard(Modifier.fillMaxWidth().testTag("vrm_dev_render_telemetry_card")) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("3D Render Pipeline Telemetry", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                val telem = renderTelemetry
                                if (telem != null) {
                                    Text(
                                        "Entities: scene=${telem.sceneEntityCount} · renderables=${telem.renderableEntityCount} · visible=${telem.visibleRenderableCount} (asset=${telem.assetRenderableCount})",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Assets: materials=${telem.materialCount} · textures=${telem.textureCount} · morphNodes=${telem.morphNodeCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Bounds: ${telem.modelBounds.formatSummary()}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Camera eye(%.2f,%.2f,%.2f) -> target(%.2f,%.2f,%.2f) · fov=%.0f° [%.2f..%.1f]".format(
                                            Locale.US,
                                            telem.cameraPosition.x, telem.cameraPosition.y, telem.cameraPosition.z,
                                            telem.cameraTarget.x, telem.cameraTarget.y, telem.cameraTarget.z,
                                            telem.cameraFovDeg, telem.cameraNear, telem.cameraFar,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "World: pos(%.2f,%.2f,%.2f) scale(%.2f,%.2f,%.2f) yaw=%.1f°".format(
                                            Locale.US,
                                            telem.modelWorldPosition.x, telem.modelWorldPosition.y, telem.modelWorldPosition.z,
                                            telem.modelWorldScale.x, telem.modelWorldScale.y, telem.modelWorldScale.z,
                                            telem.modelRootYawDeg,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Surface: viewport=${telem.viewportWidth}x${telem.viewportHeight} · swapChain=${telem.hasSwapChain} · blend=${telem.blendModeLabel} · diag=${telem.diagnosticModeActive}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        "Frames: ${telem.frameCount} (${"%.1f".format(Locale.US, telem.fps)} FPS) · Error: ${telem.lastRenderError ?: "None"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (telem.lastRenderError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    )
                                } else {
                                    Text(
                                        "Waiting for active Filament render telemetry...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        // Honest 55-Bone Verification Matrix
                        if (meta != null) {
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("55-Bone Humanoid Checklist", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    val missingRec = meta.validation.missingRecommendedBones
                                    Text(
                                        "Mapped: ${meta.validation.totalMappedBones}/55 · Not present in model: ${
                                            if (missingRec.isEmpty()) "None" else missingRec.joinToString { it.vrmName }
                                        }",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    VrmBone.entries.forEach { bone ->
                                        val nodeIdx = meta.boneToNodeIndex[bone]
                                        val nodeName = if (nodeIdx != null) meta.nodeNames.getOrNull(nodeIdx) else null
                                        val status = if (nodeIdx != null) "node[$nodeIdx] '$nodeName'" else "NOT PRESENT IN MODEL"
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(
                                                imageVector = if (nodeIdx != null) Icons.Filled.CheckCircle else Icons.Filled.Info,
                                                contentDescription = null,
                                                tint = if (nodeIdx != null) Color(0xFF16A34A) else MaterialTheme.colorScheme.outline,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = "${bone.vrmName}: $status",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Live Event Log + Copy Report
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            SectionTitle("Diagnostic Log (tag: JarvisVrm)")
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { VrmDiagnosticLog.clear() }) { Text("Clear") }
                                OutlinedButton(
                                    onClick = {
                                        val report = buildString {
                                            appendLine("=== Jarvis Mina VRM Diagnostic Report ===")
                                            appendLine("Stage: ${loadStage.label}")
                                            appendLine("Memory: ${memorySnapshot.formatSummary()}")
                                            runtimeStats?.let { st ->
                                                appendLine("File: ${st.sourceLabel} (${"%.2f".format(Locale.US, st.fileSizeMb)} MB, ${st.formatLabel})")
                                                appendLine("Load: ${st.totalLoadMs}ms (IO=${st.ioStreamMs}, glTF=${st.gltfCreateMs}, GPU=${st.resourceUploadMs})")
                                                appendLine("Bones: ${st.boundFilamentBones}/${st.mappedBones} (fingers=${st.boundFingerBones}/30)")
                                                appendLine("Springs: ${st.boundSpringJoints}/${st.totalSpringJoints} across ${st.springChainCount} chains")
                                                appendLine("Morph targets: ${st.maxMorphTargetCount}")
                                            }
                                            renderTelemetry?.let { t ->
                                                appendLine("Render: frames=${t.frameCount}, fps=${"%.1f".format(Locale.US, t.fps)}, viewport=${t.viewportWidth}x${t.viewportHeight}, swapChain=${t.hasSwapChain}, blend=${t.blendModeLabel}, diag=${t.diagnosticModeActive}")
                                                appendLine("Scene: entities=${t.sceneEntityCount}, renderables=${t.renderableEntityCount}, visible=${t.visibleRenderableCount}, assetMeshes=${t.assetRenderableCount}, materials=${t.materialCount}, textures=${t.textureCount}")
                                                appendLine("Bounds: ${t.modelBounds.formatSummary()}")
                                                appendLine("Camera: eye=${t.cameraPosition}, target=${t.cameraTarget}, fov=${t.cameraFovDeg}")
                                                appendLine("World: pos=${t.modelWorldPosition}, scale=${t.modelWorldScale}, yaw=${t.modelRootYawDeg}")
                                                appendLine("RenderError: ${t.lastRenderError ?: "None"}")
                                            }
                                            appendLine("--- Recent Logs ---")
                                            logEntries.forEach { appendLine("[${it.timestamp} ${it.level}] ${it.message}") }
                                        }
                                        clipboard.setText(AnnotatedString(report))
                                        Toast.makeText(context, "VRM diagnostic report copied!", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("vrm_dev_copy_report"),
                                ) { Text("Copy Report") }
                            }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (logEntries.isEmpty()) {
                                    Text("No diagnostic logs yet.", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                } else {
                                    logEntries.takeLast(20).forEach { e ->
                                        Text(
                                            text = "[${e.timestamp} ${e.level}] ${e.message}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (e.level == "ERR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(valueText, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
        )
    }
}
