package app.shilex.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.bugbounty.BugBountyStore
import app.shilex.android.bugbounty.SafeHttpAnalyzer
import app.shilex.android.bugbounty.ScopeProtectionEngine
import app.shilex.android.bugbounty.ScopeVerdict
import app.shilex.android.bugbounty.TermuxBridge
import app.shilex.android.bugbounty.TermuxDispatchResult
import kotlinx.coroutines.launch

private data class PendingTermuxRun(val command: String, val reason: String)

/**
 * Dedicated full-screen Authorized Bug Bounty Assistant Dashboard.
 * Provides live Termux RUN_COMMAND permission & round-trip diagnostics, opt-in Auto-Run safe
 * recon with real stdout/stderr reading, output-driven chaining, and strict ScopeProtectionEngine.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BugBountyScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val store = remember { BugBountyStore.get(context) }
    val snap by store.snapshot.collectAsStateWithLifecycle()
    val program = snap.selectedProgram
    val scope = rememberCoroutineScope()

    val connState by TermuxBridge.connectionState.collectAsStateWithLifecycle()
    val executionLog by TermuxBridge.executionLog.collectAsStateWithLifecycle()
    val autoRunEnabled by TermuxBridge.autoRunEnabled.collectAsStateWithLifecycle()
    val chainRunning by TermuxBridge.chainRunning.collectAsStateWithLifecycle()
    val chainStatus by TermuxBridge.chainStatus.collectAsStateWithLifecycle()

    var statusMessage by remember { mutableStateOf("") }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingRun by remember { mutableStateOf<PendingTermuxRun?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        TermuxBridge.loadPreferences(context)
    }

    val termuxStatus = remember(connState, autoRunEnabled, executionLog.size, refreshTick) {
        TermuxBridge.environmentStatus(context)
    }

    val termuxPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        refreshTick++
        statusMessage = if (granted) {
            "Termux RUN_COMMAND permission granted! Tap 'Test & Discover' to verify connection."
        } else {
            "Permission denied. Tap 'App Settings' to enable Termux RUN_COMMAND under Permissions."
        }
    }

    LifecycleResumeEffect(Unit) {
        refreshTick++
        onPauseOrDispose { }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("bugbounty_back_button"),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Column(Modifier.weight(1f)) {
                Text("Bug Bounty Assistant", style = MaterialTheme.typography.titleLarge)
                Text("Authorized scope-protected workspace", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section("Selected Program") {
                if (snap.programs.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        snap.programs.forEach { p ->
                            FilterChip(
                                selected = p.id == snap.selectedProgramId,
                                onClick = { store.selectProgram(p.id) },
                                label = { Text(p.name) },
                            )
                        }
                    }
                }
                if (program == null) {
                    Text(
                        "No program selected yet. Open your BugBase profile in your browser (log in yourself), then import the visible program policy below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    InfoRow(program.name, "${program.platform} · Policy v${program.policy.policyVersion}")
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(
                        onClick = { showImportDialog = true },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_import_policy_button"),
                    ) { Text(if (program == null) "Import Policy" else "Import / Update Policy") }
                    OutlinedButton(
                        onClick = { openHttpsUrl(context, program?.programUrl?.takeIf { it.isNotBlank() } ?: program?.profileUrl ?: "https://bugbase.ai/") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_bugbase_browser_button"),
                    ) { Text("Open BugBase") }
                    if (program != null) {
                        TextButton(
                            onClick = { store.deleteProgram(program.id) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }

            if (program != null) {
                ScopeSectionCard(
                    program = program,
                    onConfirmPolicyReviewed = {
                        store.confirmPolicyReviewed(program.id)
                        statusMessage = "Scope confirmed for ${program.name}."
                    },
                    onFlagRecheck = {
                        store.flagPolicyForRecheck(program.id)
                        statusMessage = "Testing paused until policy re-check is confirmed."
                    },
                )
            }

            TermuxToolsCard(
                context = context,
                program = program,
                termuxStatus = termuxStatus,
                executionLog = executionLog,
                chainRunning = chainRunning,
                chainStatus = chainStatus,
                statusMessage = statusMessage,
                onRequestPermission = { termuxPermLauncher.launch(TermuxBridge.RUN_COMMAND_PERMISSION) },
                onOpenAppInfo = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                onOpenTermux = {
                    if (!TermuxBridge.openTermuxApp(context)) {
                        statusMessage = "Could not open Termux app."
                    }
                },
                onCopySetup = {
                    copyToClipboard(context, "Termux Setup", TermuxBridge.SETUP_COMMAND)
                    statusMessage = "Setup command copied! Open Termux, paste & press Enter, then tap Test & Discover."
                },
                onTestAndDiscover = {
                    scope.launch {
                        statusMessage = "Testing real round-trip connection with Termux..."
                        when (val res = TermuxBridge.testConnectionAndDiscoverTools(context)) {
                            is TermuxDispatchResult.Sent -> statusMessage = res.message
                            is TermuxDispatchResult.Unavailable -> statusMessage = "${res.reason} ${res.setupSteps}"
                            is TermuxDispatchResult.Blocked -> statusMessage = res.reason
                        }
                        refreshTick++
                    }
                },
                onToggleAutoRun = { enabled ->
                    TermuxBridge.setAutoRunEnabled(context, enabled)
                    statusMessage = if (enabled) {
                        "Auto-Run Safe Recon ON: JARVIS can run safe in-scope read-only commands, read real Termux output, and chain the next step."
                    } else {
                        "Auto-Run Safe Recon OFF: each command asks for confirmation first."
                    }
                },
                onStartAutoChain = { target ->
                    scope.launch {
                        TermuxBridge.runAutonomousReconChain(
                            context = context,
                            target = target,
                            program = program,
                            store = store,
                            allowPortScan = false,
                            maxSteps = 5,
                        )
                    }
                },
                onStopAutoChain = { TermuxBridge.stopActiveChain() },
                onClearOutputLog = { TermuxBridge.clearExecutionLog() },
                onRunHttpCheck = { target ->
                    scope.launch {
                        statusMessage = "Running safe read-only HTTP/TLS check..."
                        SafeHttpAnalyzer.inspectTarget(target, program, store.rateLimiter).fold(
                            onSuccess = { report ->
                                if (program != null) {
                                    store.addEvidence(
                                        programId = program.id,
                                        kind = "HTTP/TLS Check",
                                        target = report.target,
                                        summary = "${report.statusLine} | ${report.observations.firstOrNull().orEmpty()}",
                                        rawSnippet = report.redactedHeaders,
                                    )
                                }
                                statusMessage = "${report.statusLine} — ${report.tlsSummary}. ${report.observations.joinToString(" ")}"
                            },
                            onFailure = { err ->
                                statusMessage = "Blocked/Failed: ${err.message}"
                            },
                        )
                    }
                },
                onAnalyzePasted = { raw, hint ->
                    val report = SafeHttpAnalyzer.analyzePastedResponse(raw, program, hint)
                    if (program != null) {
                        store.addEvidence(
                            programId = program.id,
                            kind = "Offline Response Analysis",
                            target = report.target,
                            summary = report.observations.firstOrNull().orEmpty(),
                            rawSnippet = report.redactedHeaders,
                        )
                    }
                    statusMessage = report.observations.joinToString(" ")
                },
                onPrepareCommand = { cmd ->
                    when (val verdict = ScopeProtectionEngine.validateCommand(cmd, program)) {
                        is ScopeVerdict.Blocked -> statusMessage = "BLOCKED: ${verdict.reason}"
                        is ScopeVerdict.Allowed, is ScopeVerdict.NeedsConfirmation -> {
                            if (autoRunEnabled) {
                                scope.launch {
                                    statusMessage = "Running in Termux & waiting for real output..."
                                    val (dispatch, reply) = TermuxBridge.executeAndReadOutput(
                                        context = context,
                                        rawCommand = cmd,
                                        program = program,
                                        rateLimiter = store.rateLimiter,
                                        userConfirmed = false,
                                    )
                                    statusMessage = when (dispatch) {
                                        is TermuxDispatchResult.Blocked -> "BLOCKED: ${dispatch.reason}"
                                        is TermuxDispatchResult.Unavailable -> "${dispatch.reason} ${dispatch.setupSteps}"
                                        is TermuxDispatchResult.Sent -> reply?.compactSummary(400) ?: dispatch.message
                                    }
                                }
                            } else {
                                val reason = when (verdict) {
                                    is ScopeVerdict.Allowed -> verdict.reason
                                    is ScopeVerdict.NeedsConfirmation -> verdict.reason
                                    else -> ""
                                }
                                pendingRun = PendingTermuxRun(cmd, reason)
                            }
                        }
                    }
                },
            )

            if (program != null) {
                TasksAndProgressCard(program, store)
                FindingsAndReportsCards(context, program, store) { msg -> statusMessage = msg }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showImportDialog) {
        ImportPolicyDialog(
            onDismiss = { showImportDialog = false },
            onImport = { name, url, text ->
                val (saved, changed) = store.importOrUpdateProgram(text, explicitName = name, programUrl = url)
                statusMessage = if (changed) {
                    "Policy CHANGED for ${saved.name}. Testing paused until you review & confirm updated scope."
                } else {
                    "Saved '${saved.name}' (${saved.policy.inScope.size} in-scope, ${saved.policy.outOfScope.size} out-of-scope)."
                }
                showImportDialog = false
            },
        )
    }

    pendingRun?.let { runReq ->
        ConfirmTermuxDialog(
            command = runReq.command,
            reason = runReq.reason,
            onDismiss = { pendingRun = null },
            onConfirm = { bg ->
                pendingRun = null
                if (bg) {
                    scope.launch {
                        statusMessage = "Running in Termux & waiting for real output..."
                        val (dispatch, reply) = TermuxBridge.executeAndReadOutput(
                            context = context,
                            rawCommand = runReq.command,
                            program = program,
                            rateLimiter = store.rateLimiter,
                            userConfirmed = true,
                        )
                        statusMessage = when (dispatch) {
                            is TermuxDispatchResult.Sent -> reply?.compactSummary(400) ?: dispatch.message
                            is TermuxDispatchResult.Blocked -> "BLOCKED: ${dispatch.reason}"
                            is TermuxDispatchResult.Unavailable -> "${dispatch.reason} ${dispatch.setupSteps}"
                        }
                    }
                } else {
                    statusMessage = when (
                        val res = TermuxBridge.dispatchAuthorizedCommand(
                            context = context,
                            rawCommand = runReq.command,
                            program = program,
                            rateLimiter = store.rateLimiter,
                            userConfirmed = true,
                            runInBackground = false,
                        )
                    ) {
                        is TermuxDispatchResult.Sent -> res.message
                        is TermuxDispatchResult.Blocked -> "BLOCKED: ${res.reason}"
                        is TermuxDispatchResult.Unavailable -> "${res.reason} ${res.setupSteps}"
                    }
                }
            },
        )
    }
}
