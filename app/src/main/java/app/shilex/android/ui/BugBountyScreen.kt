package app.shilex.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import app.shilex.android.bugbounty.BugBaseFetchResult
import app.shilex.android.bugbounty.BugBaseWebSync
import app.shilex.android.bugbounty.BugBountyNavigator
import app.shilex.android.bugbounty.BugBountySection
import app.shilex.android.bugbounty.BugBountyStore
import app.shilex.android.bugbounty.SafeHttpAnalyzer
import app.shilex.android.bugbounty.ScopeProtectionEngine
import app.shilex.android.bugbounty.ScopeVerdict
import app.shilex.android.bugbounty.TermuxBridge
import app.shilex.android.bugbounty.TermuxConnectionState
import app.shilex.android.bugbounty.TermuxDispatchResult
import app.shilex.android.bugbounty.TermuxTransport
import kotlinx.coroutines.launch

private data class PendingTermuxRun(val command: String, val reason: String)

/**
 * Dedicated full-screen Authorized Bug Bounty Assistant Dashboard.
 * Surfaces Termux SSH setup prominently with section tabs (SSH & Termux / All / BugBase & Scope /
 * Memory & Findings), BugBase website sync, opt-in Auto-Run safe recon with real stdout/stderr
 * reading, output-driven chaining, and strict ScopeProtectionEngine.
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

    val browserUrl by BugBountyNavigator.browserUrl.collectAsStateWithLifecycle()
    val activeSection by BugBountyNavigator.activeSection.collectAsStateWithLifecycle()
    val connState by TermuxBridge.connectionState.collectAsStateWithLifecycle()
    val executionLog by TermuxBridge.executionLog.collectAsStateWithLifecycle()
    val autoRunEnabled by TermuxBridge.autoRunEnabled.collectAsStateWithLifecycle()
    val transportMode by TermuxBridge.transportMode.collectAsStateWithLifecycle()
    val sshConfig by TermuxBridge.sshConfig.collectAsStateWithLifecycle()
    val chainRunning by TermuxBridge.chainRunning.collectAsStateWithLifecycle()
    val chainStatus by TermuxBridge.chainStatus.collectAsStateWithLifecycle()

    var statusMessage by remember { mutableStateOf("") }
    var bugBaseUrlInput by remember(program?.id) {
        mutableStateOf(program?.programUrl?.takeIf { it.isNotBlank() } ?: BugBaseWebSync.DEFAULT_BUGBASE_URL)
    }
    var fetchingBugBaseUrl by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var pendingRun by remember { mutableStateOf<PendingTermuxRun?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        TermuxBridge.loadPreferences(context)
    }

    val termuxStatus = remember(connState, autoRunEnabled, transportMode, sshConfig, executionLog.size, refreshTick) {
        TermuxBridge.environmentStatus(context)
    }
    val isTermuxConnected = termuxStatus.connectionState is TermuxConnectionState.Connected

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
        TermuxBridge.loadPreferences(context)
        refreshTick++
        onPauseOrDispose { }
    }

    val termuxCardContent: @Composable () -> Unit = {
        TermuxToolsCard(
            context = context,
            program = program,
            termuxStatus = termuxStatus,
            executionLog = executionLog,
            chainRunning = chainRunning,
            chainStatus = chainStatus,
            statusMessage = statusMessage,
            onSelectTransport = { mode ->
                TermuxBridge.setTransportMode(context, mode)
                refreshTick++
                statusMessage = if (mode == TermuxTransport.SSH) {
                    "SSH mode selected. Start sshd in Termux, enter Host/Port/Username/Password, and tap Connect SSH & Discover."
                } else {
                    "Intent Bridge (RUN_COMMAND) mode selected."
                }
            },
            onSaveAndConnectSsh = { host, portText, username, password ->
                val parsedPort = portText.toIntOrNull() ?: -1
                val err = TermuxBridge.saveSshConfig(context, host, parsedPort, username, password)
                if (err != null) {
                    statusMessage = err
                } else {
                    scope.launch {
                        statusMessage = "Connecting to Termux via SSH ($username@${host.trim().ifEmpty { "127.0.0.1" }}:$parsedPort)..."
                        when (val res = TermuxBridge.testConnectionAndDiscoverTools(context)) {
                            is TermuxDispatchResult.Sent -> statusMessage = res.message
                            is TermuxDispatchResult.Unavailable -> statusMessage = "${res.reason} ${res.setupSteps}"
                            is TermuxDispatchResult.Blocked -> statusMessage = res.reason
                        }
                        refreshTick++
                    }
                }
            },
            onDisconnectSsh = {
                scope.launch {
                    TermuxBridge.disconnectSsh()
                    refreshTick++
                    statusMessage = "Disconnected Termux SSH session."
                }
            },
            onClearSshCredentials = {
                scope.launch {
                    TermuxBridge.clearSshCredentials(context)
                    refreshTick++
                    statusMessage = "Cleared saved Termux SSH username and password."
                }
            },
            onResetSshHostKey = {
                scope.launch {
                    TermuxBridge.resetSshHostKey(context)
                    refreshTick++
                    statusMessage = "Cleared saved SSH host key. Tap Connect SSH & Discover to trust the current Termux key."
                }
            },
            onCopySshSetup = {
                copyToClipboard(context, "Termux SSH Setup", TermuxBridge.SSH_SETUP_COMMAND)
                statusMessage = "SSH setup command copied! Open Termux, paste & press Enter, set your password, then enter Username & Password here."
            },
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
            onStartAutoChain = { target, allowPortScan ->
                scope.launch {
                    TermuxBridge.runAutonomousReconChain(
                        context = context,
                        target = target,
                        program = program,
                        store = store,
                        allowPortScan = allowPortScan,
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
                                store.recordHttpReport(program.id, report)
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
    }

    val bugBaseAndScopeContent: @Composable () -> Unit = {
        Section("BugBase Website & Selected Program") {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        program?.name ?: "BugBase Website (bugbase.ai)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (program != null) {
                            "${program.platform} · Policy v${program.policy.policyVersion} · ${program.policy.inScope.size} in-scope"
                        } else {
                            "Website sync via In-App Browser or Program URL"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
                Pill(
                    if (program != null) "Synced" else "Not connected",
                    if (program != null) Accent else Muted,
                )
            }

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
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("How BugBase connects:", style = MaterialTheme.typography.labelMedium)
                    Text(
                        "1. Tap 'Open BugBase Browser' & log in yourself on bugbase.ai.\n" +
                            "2. Open any BugBase program page.\n" +
                            "3. Tap 'Sync This Page Scope' (reads only visible scope; never touches passwords or cookies).",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = bugBaseUrlInput,
                    onValueChange = { bugBaseUrlInput = it },
                    singleLine = true,
                    label = { Text("BugBase Program HTTPS URL") },
                    placeholder = { Text("https://bugbase.ai/programs/...") },
                    modifier = Modifier.weight(1f).testTag("bugbase_url_input"),
                )
                Button(
                    enabled = !fetchingBugBaseUrl,
                    onClick = {
                        scope.launch {
                            fetchingBugBaseUrl = true
                            statusMessage = "Fetching BugBase page..."
                            when (val res = BugBaseWebSync.fetchPublicProgramPage(bugBaseUrlInput)) {
                                is BugBaseFetchResult.Success -> {
                                    val (saved, changed) = store.importOrUpdateProgram(
                                        rawPolicyText = res.readableText,
                                        explicitName = res.programName,
                                        programUrl = res.finalUrl,
                                    )
                                    statusMessage = if (changed) {
                                        "Synced '${saved.name}', policy CHANGED — confirm updated scope below."
                                    } else {
                                        "Synced '${saved.name}' (${saved.policy.inScope.size} in-scope, ${saved.policy.outOfScope.size} out-of-scope)."
                                    }
                                }
                                is BugBaseFetchResult.NeedsBrowserLogin -> {
                                    statusMessage = res.reason
                                    BugBountyNavigator.openBugBaseBrowser(res.targetUrl)
                                }
                                is BugBaseFetchResult.Error -> {
                                    statusMessage = res.reason
                                }
                            }
                            fetchingBugBaseUrl = false
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("fetch_bugbase_url_button"),
                ) { Text(if (fetchingBugBaseUrl) "..." else "Fetch") }
            }

            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = {
                        val target = BugBaseWebSync.normalizeAndValidateUrl(bugBaseUrlInput)
                            .getOrDefault(program?.programUrl?.takeIf { it.isNotBlank() } ?: BugBaseWebSync.DEFAULT_BUGBASE_URL)
                        BugBountyNavigator.openBugBaseBrowser(target)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_bugbase_browser_button"),
                ) { Text("Open BugBase Browser") }
                OutlinedButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_import_policy_button"),
                ) { Text(if (program == null) "Paste Policy Text" else "Update Policy Text") }
                OutlinedButton(
                    onClick = {
                        openHttpsUrl(
                            context,
                            program?.programUrl?.takeIf { it.isNotBlank() }
                                ?: program?.profileUrl
                                ?: BugBaseWebSync.DEFAULT_BUGBASE_URL,
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_bugbase_external_button"),
                ) { Text("External Browser") }
                if (program != null) {
                    TextButton(
                        onClick = { store.deleteProgram(program.id) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                }
            }

            if (statusMessage.isNotBlank()) {
                Text(
                    statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Accent,
                    modifier = Modifier.padding(top = 2.dp),
                )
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
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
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

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Pill(
                    when (val c = termuxStatus.connectionState) {
                        is TermuxConnectionState.Connected -> "SSH: OK (${c.detectedCount})"
                        TermuxConnectionState.Checking -> "SSH: Connecting"
                        is TermuxConnectionState.Error -> "SSH: Error"
                        else -> if (termuxStatus.sshConfig.isReadyForConnect) "SSH: Saved" else "SSH: Setup"
                    },
                    when (termuxStatus.connectionState) {
                        is TermuxConnectionState.Connected -> Accent
                        is TermuxConnectionState.Error -> MaterialTheme.colorScheme.error
                        else -> Warning
                    },
                )
                Pill(
                    if (autoRunEnabled) "Auto-Run: ON" else "Auto-Run: OFF",
                    if (autoRunEnabled) Accent else Muted,
                )
                Pill(
                    if (program != null) "Scope: ${program.name}" else "Scope: None",
                    if (program != null) Accent else Muted,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    BugBountySection.TermuxSsh to "SSH & Termux",
                    BugBountySection.All to "All",
                    BugBountySection.BugBaseScope to "BugBase & Scope",
                    BugBountySection.MemoryFindings to "Findings",
                ).forEach { (section, label) ->
                    FilterChip(
                        selected = activeSection == section,
                        onClick = { BugBountyNavigator.selectSection(section) },
                        label = { Text(label) },
                        modifier = Modifier.testTag("bugbounty_tab_${section.name.lowercase()}"),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (activeSection) {
                    BugBountySection.TermuxSsh -> {
                        termuxCardContent()
                    }
                    BugBountySection.BugBaseScope -> {
                        bugBaseAndScopeContent()
                    }
                    BugBountySection.MemoryFindings -> {
                        if (program != null) {
                            TasksAndProgressCard(program, store) { msg -> statusMessage = msg }
                            FindingsAndReportsCards(context, program, store) { msg -> statusMessage = msg }
                        } else {
                            Section("Memory & Findings") {
                                Text(
                                    "Import or sync a BugBase program under 'BugBase & Scope' first to store recon memory, tasks, findings, and report drafts.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                    BugBountySection.All -> {
                        // Show Termux SSH Setup right at the top when disconnected so it's never hidden below scope rules.
                        if (!isTermuxConnected) {
                            termuxCardContent()
                            bugBaseAndScopeContent()
                        } else {
                            bugBaseAndScopeContent()
                            termuxCardContent()
                        }
                        if (program != null) {
                            TasksAndProgressCard(program, store) { msg -> statusMessage = msg }
                            FindingsAndReportsCards(context, program, store) { msg -> statusMessage = msg }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }

        browserUrl?.let { targetUrl ->
            BugBaseBrowserOverlay(
                initialUrl = targetUrl,
                onClose = { BugBountyNavigator.closeBugBaseBrowser() },
                onSyncVisiblePage = { title, url, visibleText ->
                    val (saved, changed) = store.importOrUpdateProgram(
                        rawPolicyText = visibleText,
                        explicitName = title,
                        programUrl = url,
                    )
                    bugBaseUrlInput = url
                    BugBountyNavigator.closeBugBaseBrowser()
                    statusMessage = when {
                        changed -> "Synced '${saved.name}' — policy CHANGED. Review & confirm updated scope below."
                        saved.policy.inScope.isEmpty() -> "Synced '${saved.name}' from $url, but no in-scope domains were detected on that page. Open the program's Scope/Policy tab and tap Sync again."
                        else -> "Synced '${saved.name}' (${saved.policy.inScope.size} in-scope, ${saved.policy.outOfScope.size} out-of-scope)."
                    }
                },
            )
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
