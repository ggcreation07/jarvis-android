package app.shilex.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.shilex.android.bugbounty.BugBountyFinding
import app.shilex.android.bugbounty.BugBountyProgram
import app.shilex.android.bugbounty.BugBountyStore
import app.shilex.android.bugbounty.FindingSeverity
import app.shilex.android.bugbounty.FindingStatus
import app.shilex.android.bugbounty.ScopeProtectionEngine
import app.shilex.android.bugbounty.ScopeVerdict
import app.shilex.android.bugbounty.TermuxBridge
import app.shilex.android.bugbounty.TermuxConnectionState
import app.shilex.android.bugbounty.TermuxEnvironmentStatus
import app.shilex.android.bugbounty.TermuxExecutionResult
import app.shilex.android.bugbounty.TermuxSshConfig
import app.shilex.android.bugbounty.TermuxTransport

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val mgr = context.getSystemService(ClipboardManager::class.java) ?: return
    mgr.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun openHttpsUrl(context: Context, url: String) {
    if (!url.startsWith("https://", ignoreCase = true)) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScopeSectionCard(
    program: BugBountyProgram,
    onConfirmPolicyReviewed: () -> Unit,
    onFlagRecheck: () -> Unit,
) {
    var testTarget by remember(program.id) { mutableStateOf("") }
    var testResult by remember(program.id) { mutableStateOf<ScopeVerdict?>(null) }
    val policy = program.policy

    Section("Scope & Out-of-Scope") {
        if (policy.needsRecheck) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Policy Updated — Re-check Required",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    "Testing is paused because the program policy changed (v${policy.policyVersion}). Review the scope rules below before resuming.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    onClick = onConfirmPolicyReviewed,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_policy_recheck_button"),
                ) { Text("I Reviewed — Resume Scope") }
            }
        }

        Text("In-Scope (${policy.inScope.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
        if (policy.inScope.isEmpty()) {
            Text("No in-scope assets yet. Testing stays blocked until scope is imported.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                policy.inScope.forEach { rule -> Pill("${rule.pattern} (${rule.type.label})", Accent) }
            }
        }

        Text("Out-of-Scope (${policy.outOfScope.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
        if (policy.outOfScope.isEmpty()) {
            Text("None specified — double-check the BugBase policy manually before testing.", style = MaterialTheme.typography.bodySmall, color = Muted)
        } else {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                policy.outOfScope.forEach { rule -> Pill(rule.pattern, MaterialTheme.colorScheme.error) }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        InfoRow("Rate limit", "${policy.rateLimitPerMinute} req/min (min ${policy.minDelayMs}ms spacing)")
        if (policy.allowedCategories.isNotEmpty()) {
            InfoRow("Allowed categories", policy.allowedCategories.joinToString(", "))
        }
        InfoRow("Prohibited", policy.prohibitedTechniques.joinToString(" · "))
        if (policy.accountRequirements.isNotBlank() || policy.authRequirements.isNotBlank()) {
            InfoRow(
                "Account & Auth",
                listOf(policy.accountRequirements, policy.authRequirements).filter { it.isNotBlank() }.joinToString(" | "),
            )
        }
        if (policy.disclosurePolicy.isNotBlank()) InfoRow("Disclosure policy", policy.disclosurePolicy)
        if (policy.rewardInfo.isNotBlank()) InfoRow("Rewards", policy.rewardInfo)
        if (policy.specialInstructions.isNotBlank()) InfoRow("Special instructions", policy.specialInstructions)

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text("Live Scope Tester", style = MaterialTheme.typography.labelLarge)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = testTarget,
                onValueChange = { testTarget = it },
                singleLine = true,
                label = { Text("Domain / URL / IP") },
                modifier = Modifier.weight(1f).testTag("scope_test_input"),
            )
            Button(
                onClick = { testResult = ScopeProtectionEngine.validateTarget(testTarget, program) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("scope_test_button"),
            ) { Text("Check") }
        }
        testResult?.let { v ->
            val (label, col) = when (v) {
                is ScopeVerdict.Allowed -> "IN-SCOPE: ${v.reason}" to Accent
                is ScopeVerdict.NeedsConfirmation -> "CONFIRM: ${v.reason}" to Warning
                is ScopeVerdict.Blocked -> v.reason to MaterialTheme.colorScheme.error
            }
            Text(label, style = MaterialTheme.typography.bodySmall, color = col, modifier = Modifier.padding(bottom = 6.dp))
        }
        TextButton(
            onClick = onFlagRecheck,
            modifier = Modifier.heightIn(min = 48.dp).testTag("flag_policy_recheck_button"),
        ) { Text("Mark Policy for Re-check") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TermuxToolsCard(
    context: Context,
    program: BugBountyProgram?,
    termuxStatus: TermuxEnvironmentStatus,
    executionLog: List<TermuxExecutionResult>,
    chainRunning: Boolean,
    chainStatus: String,
    statusMessage: String,
    onSelectTransport: (TermuxTransport) -> Unit,
    onSaveAndConnectSsh: (host: String, portText: String, username: String, password: String) -> Unit,
    onDisconnectSsh: () -> Unit,
    onClearSshCredentials: () -> Unit,
    onResetSshHostKey: () -> Unit,
    onCopySshSetup: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenTermux: () -> Unit,
    onCopySetup: () -> Unit,
    onTestAndDiscover: () -> Unit,
    onToggleAutoRun: (Boolean) -> Unit,
    onStartAutoChain: (target: String, allowPortScan: Boolean) -> Unit,
    onStopAutoChain: () -> Unit,
    onClearOutputLog: () -> Unit,
    onRunHttpCheck: (String) -> Unit,
    onAnalyzePasted: (String, String) -> Unit,
    onPrepareCommand: (String) -> Unit,
) {
    var target by remember(program?.id) {
        mutableStateOf(program?.policy?.inScope?.firstOrNull()?.pattern?.removePrefix("*.")?.let { "www.$it" }.orEmpty())
    }
    var customCmd by remember { mutableStateOf("") }
    var pastedResponse by remember { mutableStateOf("") }
    var includePortScan by remember { mutableStateOf(false) }

    var sshHost by remember(termuxStatus.sshConfig.host) { mutableStateOf(termuxStatus.sshConfig.host) }
    var sshPort by remember(termuxStatus.sshConfig.port) { mutableStateOf(termuxStatus.sshConfig.port.toString()) }
    var sshUsername by remember(termuxStatus.sshConfig.username) { mutableStateOf(termuxStatus.sshConfig.username) }
    var sshPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    val isChecking = termuxStatus.connectionState is TermuxConnectionState.Checking

    val (connLabel, connColor) = when (val c = termuxStatus.connectionState) {
        TermuxConnectionState.NotChecked -> {
            if (termuxStatus.transportMode == TermuxTransport.SSH && termuxStatus.sshConfig.isReadyForConnect) {
                "Saved — tap Connect" to Warning
            } else {
                "Not connected" to Muted
            }
        }
        TermuxConnectionState.TermuxNotInstalled -> "Termux missing" to MaterialTheme.colorScheme.error
        TermuxConnectionState.ServiceUnavailable -> "Old/stub Termux" to MaterialTheme.colorScheme.error
        TermuxConnectionState.PermissionRequired -> "Permission needed" to Warning
        TermuxConnectionState.Checking -> "Connecting..." to Accent
        is TermuxConnectionState.Connected -> "Connected (${c.detectedCount} tools)" to Accent
        is TermuxConnectionState.Error -> "Error" to MaterialTheme.colorScheme.error
    }

    Section("Termux SSH & Safe Recon") {
        Text(
            if (termuxStatus.termuxInstalled) {
                "External Termux app detected on phone — connect via SSH (recommended) so JARVIS runs authorized read-only commands and reads real output."
            } else {
                "Termux is a separate app (not built inside JARVIS). Install Termux from GitHub/F-Droid, then connect via SSH here."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (termuxStatus.transportMode == TermuxTransport.SSH) "Termux SSH Link" else "Termux Intent Link",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (termuxStatus.transportMode == TermuxTransport.SSH) {
                        val userPart = termuxStatus.sshConfig.username.ifBlank { "username?" }
                        "$userPart@${termuxStatus.sshConfig.host}:${termuxStatus.sshConfig.port}" +
                            if (termuxStatus.sshConfig.hasPassword) " · password saved" else " · password needed"
                    } else {
                        buildString {
                            append(if (termuxStatus.termuxInstalled) "App OK" else "App missing")
                            append(" · Service ")
                            append(if (termuxStatus.runCommandServiceAvailable) "OK" else "missing")
                            append(" · Perm ")
                            append(if (termuxStatus.runCommandPermissionGranted) "OK" else "needed")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            Pill(connLabel, connColor)
        }

        FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = termuxStatus.transportMode == TermuxTransport.SSH,
                onClick = { onSelectTransport(TermuxTransport.SSH) },
                label = { Text("SSH (Port 8022)") },
                modifier = Modifier.testTag("termux_mode_ssh_chip"),
            )
            FilterChip(
                selected = termuxStatus.transportMode == TermuxTransport.RUN_COMMAND,
                onClick = { onSelectTransport(TermuxTransport.RUN_COMMAND) },
                label = { Text("Intent Bridge") },
                modifier = Modifier.testTag("termux_mode_intent_chip"),
            )
        }

        (termuxStatus.connectionState as? TermuxConnectionState.Error)?.let { err ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.1f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(err.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (err.setupHint.isNotBlank()) {
                    Text(err.setupHint, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }

        if (termuxStatus.transportMode == TermuxTransport.SSH) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = sshHost,
                    onValueChange = { sshHost = it },
                    singleLine = true,
                    label = { Text("Host") },
                    placeholder = { Text(TermuxSshConfig.DEFAULT_HOST) },
                    modifier = Modifier.weight(1.7f).testTag("termux_ssh_host_input"),
                )
                OutlinedTextField(
                    value = sshPort,
                    onValueChange = { sshPort = it.filter(Char::isDigit).take(5) },
                    singleLine = true,
                    label = { Text("Port") },
                    placeholder = { Text("8022") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f).testTag("termux_ssh_port_input"),
                )
            }
            OutlinedTextField(
                value = sshUsername,
                onValueChange = { sshUsername = it },
                singleLine = true,
                label = { Text("Username (run 'whoami' in Termux)") },
                placeholder = { Text("u0_a...") },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("termux_ssh_username_input"),
            )
            OutlinedTextField(
                value = sshPassword,
                onValueChange = { sshPassword = it },
                singleLine = true,
                label = {
                    Text(
                        if (termuxStatus.sshConfig.hasPassword) "Password (saved — type to change)" else "Password (set via 'passwd' in Termux)",
                    )
                },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(
                        onClick = { showPassword = !showPassword },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (showPassword) "Hide" else "Show") }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("termux_ssh_password_input"),
            )
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    enabled = !isChecking,
                    onClick = { onSaveAndConnectSsh(sshHost, sshPort, sshUsername, sshPassword) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("connect_termux_ssh_button"),
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Connecting...")
                    } else {
                        Text("Connect SSH & Discover")
                    }
                }
                OutlinedButton(
                    onClick = onCopySshSetup,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("copy_termux_ssh_setup_button"),
                ) { Text("Copy SSH Setup") }
                if (termuxStatus.termuxInstalled) {
                    OutlinedButton(
                        onClick = onOpenTermux,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_termux_app_button"),
                    ) { Text("Open Termux") }
                } else {
                    OutlinedButton(
                        onClick = { openHttpsUrl(context, "https://github.com/termux/termux-app/releases") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("get_termux_app_button"),
                    ) { Text("Get Termux App") }
                }
                if (termuxStatus.connectionState is TermuxConnectionState.Connected) {
                    TextButton(
                        onClick = onDisconnectSsh,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("disconnect_termux_ssh_button"),
                    ) { Text("Disconnect") }
                }
                if (termuxStatus.sshConfig.hasPassword || termuxStatus.sshConfig.username.isNotBlank()) {
                    TextButton(
                        onClick = {
                            sshPassword = ""
                            onClearSshCredentials()
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("clear_ssh_credentials_button"),
                    ) { Text("Clear Saved SSH", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(
                    onClick = onResetSshHostKey,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reset_ssh_hostkey_button"),
                ) { Text("Reset Host Key") }
            }
            if (statusMessage.isNotBlank()) {
                val msgColor = if (
                    statusMessage.startsWith("BLOCKED", true) ||
                    statusMessage.contains("refused", true) ||
                    statusMessage.contains("failed", true) ||
                    statusMessage.contains("timed out", true) ||
                    statusMessage.contains("Enter ", true)
                ) {
                    MaterialTheme.colorScheme.error
                } else {
                    Accent
                }
                Text(
                    statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = msgColor,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("3-Step Termux SSH Setup:", style = MaterialTheme.typography.labelMedium)
                Text(
                    "1. Tap 'Copy SSH Setup', open Termux, paste & press Enter (installs OpenSSH, enables password login, runs passwd & starts sshd on port 8022).\n" +
                        "2. Copy the printed Username (from 'whoami') into Username above, keep Host 127.0.0.1 & Port 8022, enter the password you set.\n" +
                        "3. Tap 'Connect SSH & Discover', then switch ON 'Auto-Run Safe Recon' below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                Text(
                    "pkg update -y && pkg install openssh -y\npasswd\nsshd\nwhoami",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = Muted,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (termuxStatus.termuxInstalled && !termuxStatus.runCommandPermissionGranted) {
                    Button(
                        onClick = onRequestPermission,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("grant_termux_permission_button"),
                    ) { Text("Grant Permission") }
                    OutlinedButton(
                        onClick = onOpenAppInfo,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_termux_app_info_button"),
                    ) { Text("App Settings") }
                }
                Button(
                    onClick = onTestAndDiscover,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("discover_termux_tools_button"),
                ) { Text("Test & Discover") }
                OutlinedButton(
                    onClick = onCopySetup,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("copy_termux_setup_button"),
                ) { Text("Copy Setup Cmd") }
                if (termuxStatus.termuxInstalled) {
                    OutlinedButton(
                        onClick = onOpenTermux,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_termux_app_button"),
                    ) { Text("Open Termux") }
                } else {
                    OutlinedButton(
                        onClick = { openHttpsUrl(context, "https://github.com/termux/termux-app/releases") },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("get_termux_app_intent_button"),
                    ) { Text("Get Termux App") }
                }
            }
            Text(
                "One-time setup in Termux (tap Copy Setup Cmd → paste in Termux):\n${TermuxBridge.SETUP_COMMAND}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = Muted,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Auto-Run Safe Recon", style = MaterialTheme.typography.titleSmall)
                Text(
                    "When ON, JARVIS runs safe read-only in-scope commands in background, reads real Termux output, and runs the next step automatically. Destructive/out-of-scope commands stay blocked.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            Switch(
                checked = termuxStatus.autoRunEnabled,
                onCheckedChange = onToggleAutoRun,
                modifier = Modifier.testTag("termux_autorun_switch"),
            )
        }

        FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            termuxStatus.tools.forEach { t ->
                Pill("${t.binary}: ${if (t.installed) "OK" else "missing"}", if (t.installed) Accent else Muted)
            }
        }
        val missingHints = termuxStatus.tools.filterNot { it.installed }.take(4)
        if (missingHints.isNotEmpty()) {
            Text("Install hints:", style = MaterialTheme.typography.labelMedium, color = Muted)
            missingHints.forEach { spec ->
                Text(
                    "• ${spec.binary}: ${spec.installHint}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text("Safe Target Recon (Scope-Protected)", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = target,
            onValueChange = { target = it },
            singleLine = true,
            label = { Text("In-scope target host / URL") },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("recon_target_input"),
        )
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (chainRunning) {
                Button(
                    onClick = onStopAutoChain,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("stop_auto_chain_button"),
                ) { Text("Stop Chain") }
            } else {
                Button(
                    onClick = { onStartAutoChain(target, includePortScan) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("start_auto_chain_button"),
                ) { Text("Run Smart Auto-Chain") }
            }
            FilterChip(
                selected = includePortScan,
                onClick = { includePortScan = !includePortScan },
                label = { Text("Include nmap -sV") },
                modifier = Modifier.testTag("chain_include_ports_chip"),
            )
            OutlinedButton(
                onClick = { onRunHttpCheck(target) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("safe_http_check_button"),
            ) { Text("In-App HTTP/TLS") }
            listOf("dns" to "DNS", "whois" to "WHOIS", "headers" to "curl -I", "tls" to "TLS", "subdomains" to "Subfinder", "tech" to "httpx", "ports" to "nmap -sV").forEach { (kind, label) ->
                OutlinedButton(
                    onClick = {
                        val cmd = TermuxBridge.buildSafeTemplate(kind, target, program?.policy?.rateLimitPerMinute ?: 20)
                        if (cmd != null) {
                            customCmd = cmd
                            onPrepareCommand(cmd)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("termux_template_$kind"),
                ) { Text(label) }
            }
        }
        if (chainStatus.isNotBlank()) {
            Text(chainStatus, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(top = 6.dp))
        }
        OutlinedTextField(
            value = customCmd,
            onValueChange = { customCmd = it },
            label = { Text("Validate / Send Termux Command") },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("termux_command_input"),
        )
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onPrepareCommand(customCmd) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("validate_run_termux_button"),
            ) { Text(if (termuxStatus.autoRunEnabled) "Run & Read Output" else "Validate & Confirm Run") }
            TextButton(
                onClick = { copyToClipboard(context, "Termux command", customCmd) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Copy") }
        }
        if (statusMessage.isNotBlank()) {
            Text(statusMessage, style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(vertical = 4.dp))
        }

        if (executionLog.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Live Termux Output (${executionLog.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onClearOutputLog, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear") }
            }
            executionLog.take(6).forEach { entry ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.command, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        val badgeColor = when {
                            entry.isSuccess -> Accent
                            entry.timedOut || entry.isPluginFailure -> MaterialTheme.colorScheme.error
                            else -> Warning
                        }
                        Pill(if (entry.timedOut) "timeout" else if (entry.isPluginFailure) "err ${entry.pluginErrCode}" else "exit ${entry.exitCode}", badgeColor)
                    }
                    Text(
                        entry.compactSummary(700),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Text("Offline HTTP Response Analyzer", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = pastedResponse,
            onValueChange = { pastedResponse = it },
            label = { Text("Paste HTTP headers / response (auto-redacts secrets)") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("paste_response_input"),
        )
        OutlinedButton(
            onClick = { onAnalyzePasted(pastedResponse, target) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("analyze_pasted_response_button"),
        ) { Text("Analyze Response Offline") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindingsAndReportsCards(
    context: Context,
    program: BugBountyProgram,
    store: BugBountyStore,
    onFeedback: (String) -> Unit,
) {
    var title by remember(program.id) { mutableStateOf("") }
    var asset by remember(program.id) { mutableStateOf("") }
    var category by remember(program.id) { mutableStateOf("") }
    var summary by remember(program.id) { mutableStateOf("") }
    var evidence by remember(program.id) { mutableStateOf("") }
    var severity by remember { mutableStateOf(FindingSeverity.Low) }

    Section("Findings (${program.findings.size})") {
        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Finding title") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        OutlinedTextField(value = asset, onValueChange = { asset = it }, label = { Text("Affected in-scope asset") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        OutlinedTextField(value = category, onValueChange = { category = it }, label = { Text("Category (CORS, Misconfig, IDOR...)") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        OutlinedTextField(value = summary, onValueChange = { summary = it }, label = { Text("Summary / impact observation") }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        OutlinedTextField(value = evidence, onValueChange = { evidence = it }, label = { Text("Evidence (secrets auto-redacted)") }, minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            FindingSeverity.entries.forEach { sev ->
                FilterChip(
                    selected = severity == sev,
                    onClick = { severity = sev },
                    label = { Text(sev.label) },
                )
            }
        }
        Button(
            onClick = {
                if (title.isBlank() || asset.isBlank()) {
                    onFeedback("Enter title and asset first.")
                } else {
                    store.addFinding(program.id, title, category, asset, severity, summary, evidence)
                    title = ""
                    asset = ""
                    category = ""
                    summary = ""
                    evidence = ""
                    onFeedback("Saved as Potential. Confirm only after attaching proof.")
                }
            },
            modifier = Modifier.heightIn(min = 48.dp).testTag("add_finding_button"),
        ) { Text("Save Finding (Potential)") }

        program.findings.forEach { f ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            FindingRow(context, program, f, store, onFeedback)
        }
    }

    Section("Evidence (${program.evidence.size})") {
        if (program.evidence.isEmpty()) {
            Text("No evidence captured yet. Run a Safe HTTP/TLS check or Termux recon.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            program.evidence.take(15).forEach { e ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("${e.kind} · ${e.target}", style = MaterialTheme.typography.labelLarge)
                    Text(e.summary, style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (e.rawSnippet.isNotBlank()) {
                        Text(
                            e.rawSnippet.take(500),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }

    Section("Bug Report Drafts (${program.reportDrafts.size})") {
        if (program.reportDrafts.isEmpty()) {
            Text("Tap 'Draft Report' on any finding to generate a BugBase-ready Markdown draft.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(vertical = 8.dp))
        } else {
            program.reportDrafts.forEach { d ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(d.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Pill(d.severity.label, Accent)
                    }
                    Text(d.markdown, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    TextButton(
                        onClick = {
                            copyToClipboard(context, "Bug Bounty Report", d.markdown)
                            onFeedback("Copied Markdown report draft to clipboard.")
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Copy Markdown Report") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingRow(
    context: Context,
    program: BugBountyProgram,
    finding: BugBountyFinding,
    store: BugBountyStore,
    onFeedback: (String) -> Unit,
) {
    val badgeColor = when (finding.status) {
        FindingStatus.Confirmed -> Accent
        FindingStatus.NeedsVerification -> Warning
        FindingStatus.Potential -> Muted
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(finding.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Pill(finding.status.label, badgeColor)
        }
        Text("${finding.severity.label} · ${finding.category} · ${finding.asset}", style = MaterialTheme.typography.bodySmall, color = Muted)
        if (finding.summary.isNotBlank()) Text(finding.summary, style = MaterialTheme.typography.bodySmall)
        if (finding.evidence.isNotEmpty()) {
            Text("Evidence: ${finding.evidence.joinToString(" | ")}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FindingStatus.entries.forEach { st ->
                FilterChip(
                    selected = finding.status == st,
                    onClick = {
                        store.updateFindingStatus(program.id, finding.id, st).onSuccess {
                            onFeedback("Status updated to ${st.label}.")
                        }.onFailure { err ->
                            onFeedback(err.message ?: "Could not update status.")
                        }
                    },
                    label = { Text(st.label) },
                )
            }
            TextButton(
                onClick = {
                    val draft = store.generateReportDraft(program.id, finding.id)
                    if (draft != null) {
                        copyToClipboard(context, draft.title, draft.markdown)
                        onFeedback("Report draft created & copied to clipboard.")
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Draft Report") }
            TextButton(
                onClick = { store.deleteFinding(program.id, finding.id) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TasksAndProgressCard(
    program: BugBountyProgram,
    store: BugBountyStore,
    onFeedback: (String) -> Unit = {},
) {
    var newTask by remember(program.id) { mutableStateOf("") }
    var newAsset by remember(program.id) { mutableStateOf("") }
    var notesDraft by remember(program.id, program.progressNotes) { mutableStateOf(program.progressNotes) }
    val mem = program.reconMemory
    val phases = listOf("Scope Review", "Recon", "Endpoint Mapping", "Vuln Testing", "Reporting")

    Section("JARVIS Hunting Memory & Progress") {
        Text(
            "JARVIS automatically remembers discovered subdomains, live hosts, tech, ports, checks, notes, and tasks for ${program.name}.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        InfoRow("Current phase", program.testingPhase)
        FlowRow(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            phases.forEach { ph ->
                FilterChip(
                    selected = program.testingPhase.equals(ph, ignoreCase = true),
                    onClick = {
                        store.updateProgress(program.id, phase = ph)
                        onFeedback("Phase set to $ph.")
                    },
                    label = { Text(ph) },
                )
            }
        }

        if (mem.subdomains.isNotEmpty()) {
            Text("Remembered Subdomains (${mem.subdomains.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                mem.subdomains.take(15).forEach { Pill(it, Accent) }
            }
        }
        if (mem.liveHosts.isNotEmpty()) {
            Text("Live Hosts & URLs (${mem.liveHosts.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            mem.liveHosts.take(8).forEach { hostLine ->
                Text("• $hostLine", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Muted)
            }
        }
        if (mem.technologies.isNotEmpty()) {
            Text("Tech Stack", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                mem.technologies.take(12).forEach { Pill(it, Accent) }
            }
        }
        if (mem.openPorts.isNotEmpty()) {
            Text("Open Ports", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            mem.openPorts.take(10).forEach { pLine ->
                Text("• $pLine", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Muted)
            }
        }
        if (mem.customAssets.isNotEmpty()) {
            Text("Noted Endpoints & Assets (${mem.customAssets.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                mem.customAssets.take(15).forEach { Pill(it, Warning) }
            }
        }
        if (mem.completedChecks.isNotEmpty()) {
            Text("Recent Completed Checks (${mem.completedChecks.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            mem.completedChecks.takeLast(5).forEach { chk ->
                Text("✓ $chk", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Muted)
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newAsset,
                onValueChange = { newAsset = it },
                singleLine = true,
                label = { Text("Remember endpoint / param / asset") },
                modifier = Modifier.weight(1f).testTag("remember_asset_input"),
            )
            Button(
                onClick = {
                    if (newAsset.isNotBlank()) {
                        store.recordReconObservation(program.id, customAssets = listOf(newAsset))
                        onFeedback("Remembered '${newAsset.trim()}' in ${program.name} memory.")
                        newAsset = ""
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("remember_asset_button"),
            ) { Text("Save") }
        }

        OutlinedTextField(
            value = notesDraft,
            onValueChange = { notesDraft = it },
            label = { Text("Hunting notes & next test ideas (auto-recalled by JARVIS)") },
            minLines = 2,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("hunting_notes_input"),
        )
        OutlinedButton(
            onClick = {
                store.updateProgress(program.id, replaceNotes = notesDraft)
                onFeedback("Hunting notes saved to JARVIS memory.")
            },
            modifier = Modifier.padding(top = 6.dp).heightIn(min = 48.dp).testTag("save_hunting_notes_button"),
        ) { Text("Save Hunting Notes") }

        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newTask,
                onValueChange = { newTask = it },
                singleLine = true,
                label = { Text("Add pending verification task") },
                modifier = Modifier.weight(1f).testTag("add_task_input"),
            )
            Button(
                onClick = {
                    if (newTask.isNotBlank()) {
                        store.addTask(program.id, newTask)
                        newTask = ""
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("add_task_button"),
            ) { Text("Add") }
        }
        program.pendingTasks.forEach { task ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = task.done,
                    onCheckedChange = { store.toggleTask(program.id, task.id) },
                )
                Text(task.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { store.deleteTask(program.id, task.id) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Remove") }
            }
        }
    }
}

@Composable
internal fun ImportPolicyDialog(
    onDismiss: () -> Unit,
    onImport: (name: String, url: String, policyText: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import BugBase Policy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste the visible policy page text after logging into BugBase yourself. Never paste passwords, cookies, or session tokens.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Program name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Program HTTPS URL (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Policy text (In Scope / Out of Scope / Rules / Rate Limit)") },
                    minLines = 5,
                    maxLines = 9,
                    modifier = Modifier.fillMaxWidth().testTag("import_policy_text_input"),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = text.trim().length >= 8,
                onClick = { onImport(name, url, text) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("import_policy_confirm_button"),
            ) { Text("Save Program") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        },
    )
}

@Composable
internal fun ConfirmTermuxDialog(
    command: String,
    reason: String,
    onConfirm: (runInBackground: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm Termux Command") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reason, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(4.dp))
                Text(
                    command,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(true) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_termux_run_button"),
            ) { Text("Run & Read Output") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { onConfirm(false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_termux_open_button"),
                ) { Text("Open Termux") }
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            }
        },
    )
}
