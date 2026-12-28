package app.shilex.android.tools

import android.content.Intent
import android.net.Uri
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.bugbounty.BugBountyNavigator
import app.shilex.android.bugbounty.BugBountyStore
import app.shilex.android.bugbounty.FindingSeverity
import app.shilex.android.bugbounty.FindingStatus
import app.shilex.android.bugbounty.SafeHttpAnalyzer
import app.shilex.android.bugbounty.ScopeProtectionEngine
import app.shilex.android.bugbounty.ScopeVerdict
import app.shilex.android.bugbounty.SecretRedactor
import app.shilex.android.bugbounty.TermuxBridge
import app.shilex.android.bugbounty.TermuxConnectionState
import app.shilex.android.bugbounty.TermuxDispatchResult
import org.json.JSONObject

/**
 * Gemini voice tools for the Authorized Bug Bounty Assistant.
 * - Never extracts credentials, cookies, or session tokens.
 * - Enforces [ScopeProtectionEngine] before any recon check or Termux command.
 * - Requires user confirmation inside the dashboard before dispatching Termux commands.
 * - Never auto-marks findings as Confirmed without supporting evidence.
 */
object BugBountyTools {
    fun all(): List<PhoneTool> = listOf(
        ShowCommands,
        OpenProfile,
        ProgramInfo,
        HuntingMemory,
        CheckScope,
        ImportPolicy,
        SafeRecon,
        AnalyzeResponse,
        ManageFinding,
        PrepareReport,
        TermuxStatus,
        TermuxRun,
        TermuxAutoChain,
    )

    private object OpenProfile : PhoneTool {
        override val name = "bugbounty_open_profile"

        override fun declaration() = Schema.function(
            name,
            "Opens the Bug Bounty Dashboard, opens the Termux SSH Setup screen directly, opens the built-in In-App BugBase Browser (so the user can log into bugbase.ai and tap Sync This Page Scope), OR opens BugBase in an external browser.",
            Schema.string("destination", "What to open.", required = false, choices = listOf("dashboard", "termux_ssh", "bugbase_browser", "bugbase_profile", "selected_program")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val dest = args.text("destination").ifEmpty { "selected_program" }
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
            if (dest == "dashboard") {
                BugBountyNavigator.openDashboard()
                return Results.done("Opened the Bug Bounty dashboard.")
            }
            if (dest == "termux_ssh") {
                BugBountyNavigator.openTermuxSshSetup()
                return Results.done("Opened the Termux SSH Setup screen in the Bug Bounty dashboard.")
            }
            val url = when {
                dest == "selected_program" && !program?.programUrl.isNullOrBlank() -> program!!.programUrl
                !program?.profileUrl.isNullOrBlank() -> program!!.profileUrl
                else -> "https://bugbase.ai/"
            }
            if (!url.startsWith("https://", ignoreCase = true)) {
                return Results.failed("unsafe_url", "Only HTTPS URLs can be opened for BugBase.")
            }
            if (dest == "bugbase_browser") {
                BugBountyNavigator.openBugBaseBrowser(url)
                return Results.done("Opened BugBase inside the In-App Browser. Log in on bugbase.ai, open any program page, and tap 'Sync This Page Scope to JARVIS'.")
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return host.openApp(intent, "BugBase", "Opened ${if (dest == "selected_program" && program != null) program.name else "BugBase"} in your browser.")
        }
    }

    private object ProgramInfo : PhoneTool {
        override val name = "bugbounty_program_info"

        override fun declaration() = Schema.function(
            name,
            "Explains the selected bug bounty program's scope, out-of-scope assets, rules, rate limit, disclosure policy, rewards, testing progress, or lists all saved programs.",
            Schema.string("section", "Which details to summarize.", required = false, choices = listOf("summary", "in_scope", "out_of_scope", "rules", "progress", "list_programs")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BugBountyStore.get(host.context)
            val section = args.text("section").ifEmpty { "summary" }
            if (section == "list_programs") {
                val snap = store.current()
                if (snap.programs.isEmpty()) {
                    return Results.done("No bug bounty programs saved yet. Open BugBase and import a program policy from the Bug Bounty dashboard.")
                }
                val list = snap.programs.joinToString("; ") { p ->
                    val active = if (p.id == snap.selectedProgramId) " [selected]" else ""
                    val warn = if (p.policy.needsRecheck) " [policy updated: re-check needed]" else ""
                    "${p.name} (${p.platform}, ${p.policy.inScope.size} in-scope)$active$warn"
                }
                return Results.done("Saved programs: $list.")
            }
            val p = store.selectedProgram()
                ?: return Results.done("No bug bounty program is selected yet. Open the Bug Bounty dashboard to import a BugBase program policy.")
            val pol = p.policy
            val recheck = if (pol.needsRecheck) " WARNING: Policy changed — review & confirm updated scope before testing." else ""
            val msg = when (section) {
                "in_scope" -> if (pol.inScope.isEmpty()) "No in-scope assets recorded yet for ${p.name}." else
                    "${p.name} in-scope (${pol.inScope.size}): ${pol.inScope.joinToString(", ") { it.pattern }}.$recheck"
                "out_of_scope" -> if (pol.outOfScope.isEmpty()) "No out-of-scope assets recorded yet for ${p.name}." else
                    "${p.name} out-of-scope (${pol.outOfScope.size}): ${pol.outOfScope.joinToString(", ") { it.pattern }}.$recheck"
                "rules" -> "Rules for ${p.name}: Rate limit ${pol.rateLimitPerMinute} req/min (min ${pol.minDelayMs}ms delay). " +
                    "Allowed: ${pol.allowedCategories.joinToString(", ").ifEmpty { "not specified" }}. " +
                    "Prohibited: ${pol.prohibitedTechniques.joinToString("; ")}. " +
                    "Disclosure: ${pol.disclosurePolicy.ifEmpty { "not specified" }}. " +
                    "Account/Auth: ${listOf(pol.accountRequirements, pol.authRequirements).filter { it.isNotBlank() }.joinToString(" | ").ifEmpty { "not specified" }}.$recheck"
                "progress" -> "${p.name} phase: ${p.testingPhase}. Findings: ${p.findings.size} " +
                    "(${p.findings.count { it.status == FindingStatus.Confirmed }} confirmed, " +
                    "${p.findings.count { it.status == FindingStatus.NeedsVerification }} needs verification, " +
                    "${p.findings.count { it.status == FindingStatus.Potential }} potential). " +
                    "Pending tasks: ${p.pendingTasks.count { !it.done }}. Evidence: ${p.evidence.size}. Drafts: ${p.reportDrafts.size}.$recheck"
                else -> "${p.name} (${p.platform}). In-scope: ${pol.inScope.joinToString(", ") { it.pattern }.ifEmpty { "unclear/empty" }}. " +
                    "Out-of-scope: ${pol.outOfScope.joinToString(", ") { it.pattern }.ifEmpty { "none listed" }}. " +
                    "Rate limit: ${pol.rateLimitPerMinute} req/min. Rewards: ${pol.rewardInfo.ifEmpty { "not listed" }}. " +
                    "Phase: ${p.testingPhase}. Findings: ${p.findings.size}.$recheck"
            }
            return Results.done(msg)
        }
    }

    private object CheckScope : PhoneTool {
        override val name = "bugbounty_check_scope"

        override fun declaration() = Schema.function(
            name,
            "Validates a domain, subdomain, URL, IP, or Termux command against the selected bug bounty program's Scope Protection Engine.",
            Schema.string("target", "Domain, URL, IP, or Termux command to validate.", required = true),
            Schema.boolean("is_command", "Set true if target is a full Termux CLI command."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val raw = args.text("target")
            val isCommand = args.optBoolean("is_command", false)
            val program = BugBountyStore.get(host.context).selectedProgram()
            val verdict = if (isCommand) {
                ScopeProtectionEngine.validateCommand(raw, program)
            } else {
                ScopeProtectionEngine.validateTarget(raw, program)
            }
            return when (verdict) {
                is ScopeVerdict.Allowed -> Results.done("ALLOWED: ${verdict.reason}")
                is ScopeVerdict.NeedsConfirmation -> Results.done("NEEDS CONFIRMATION: ${verdict.reason}")
                is ScopeVerdict.Blocked -> Results.failed(verdict.code, verdict.reason)
            }
        }
    }

    private object ImportPolicy : PhoneTool {
        override val name = "bugbounty_import_policy"

        override fun declaration() = Schema.function(
            name,
            "Imports or updates a bug bounty program's visible policy text (scope, out-of-scope, rules, rate limit, disclosure, rewards) into isolated local memory. Never include passwords, cookies, or tokens.",
            Schema.string("policy_text", "Visible program policy text copied from BugBase.", required = true),
            Schema.string("program_name", "Optional explicit program name."),
            Schema.string("program_url", "Optional HTTPS URL of the program page."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val text = args.text("policy_text")
            if (text.length < 10) {
                return Results.failed("policy_too_short", "Provide the visible program policy text including scope details.")
            }
            val (program, changed) = BugBountyStore.get(host.context).importOrUpdateProgram(
                rawPolicyText = text,
                explicitName = args.text("program_name"),
                programUrl = args.text("program_url"),
            )
            val note = if (changed) {
                " Policy CHANGED from previous saved version — flagged for re-check. Testing is paused until you confirm the updated scope in the Bug Bounty dashboard."
            } else {
                ""
            }
            return Results.done(
                "Saved '${program.name}' with ${program.policy.inScope.size} in-scope and " +
                    "${program.policy.outOfScope.size} out-of-scope rules (rate limit ${program.policy.rateLimitPerMinute} req/min).$note",
            )
        }
    }

    private object SafeRecon : PhoneTool {
        override val name = "bugbounty_safe_recon"

        override fun declaration() = Schema.function(
            name,
            "Runs a safe read-only in-app HTTP/TLS/security-header check on an IN-SCOPE target (uses no Gemini quota) OR prepares a scope-validated Termux command template for user confirmation. Never runs destructive or out-of-scope actions.",
            Schema.string("target", "In-scope domain or HTTPS URL.", required = true),
            Schema.string("mode", "Type of safe check.", required = false, choices = listOf("http_headers", "dns", "whois", "tls", "subdomains", "tech", "ports")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "No bug bounty program selected. Import a program policy first.")
            val target = args.text("target")
            val mode = args.text("mode").ifEmpty { "http_headers" }
            val scopeCheck = ScopeProtectionEngine.validateTarget(target, program)
            if (scopeCheck is ScopeVerdict.Blocked) {
                return Results.failed(scopeCheck.code, scopeCheck.reason)
            }
            if (mode == "http_headers") {
                val res = SafeHttpAnalyzer.inspectTarget(target, program, store.rateLimiter)
                return res.fold(
                    onSuccess = { report ->
                        store.addEvidence(
                            programId = program.id,
                            kind = "Safe HTTP/TLS Check",
                            target = report.target,
                            summary = "${report.statusLine} | ${report.observations.firstOrNull().orEmpty()}",
                            rawSnippet = report.redactedHeaders,
                        )
                        store.recordHttpReport(program.id, report)
                        Results.done(
                            "${report.target}: ${report.statusLine}. TLS: ${report.tlsSummary}. " +
                                "Tech: ${report.technologies.joinToString(", ").ifEmpty { "none disclosed" }}. " +
                                "Observations: ${report.observations.joinToString(" ")}",
                        )
                    },
                    onFailure = { err ->
                        Results.failed("recon_failed", err.message ?: "Safe HTTP check failed.")
                    },
                )
            }
            val cmd = TermuxBridge.buildSafeTemplate(mode, target, program.policy.rateLimitPerMinute)
                ?: return Results.failed("bad_template", "Unsupported recon mode or invalid target.")
            val cmdVerdict = ScopeProtectionEngine.validateCommand(cmd, program)
            if (cmdVerdict is ScopeVerdict.Blocked) {
                return Results.failed(cmdVerdict.code, cmdVerdict.reason)
            }
            BugBountyNavigator.openDashboard()
            return Results.done(
                "Prepared safe Termux command (NOT auto-run — user confirmation required in Bug Bounty dashboard): `$cmd`. " +
                    "Reason: ${(cmdVerdict as? ScopeVerdict.NeedsConfirmation)?.reason ?: "Scope validated."}",
            )
        }
    }

    private object AnalyzeResponse : PhoneTool {
        override val name = "bugbounty_analyze_response"

        override fun declaration() = Schema.function(
            name,
            "Analyzes a raw/pasted HTTP response (headers/status/redirect) for missing security headers, CORS issues, cookie flags, tech disclosure, and out-of-scope redirects. Offline, zero network requests, secrets redacted.",
            Schema.string("raw_response", "HTTP response headers or snippet to inspect.", required = true),
            Schema.string("target", "Optional target URL/host context."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val raw = SecretRedactor.redact(args.text("raw_response"))
            if (raw.isBlank()) return Results.failed("empty_response", "Provide HTTP response headers to analyze.")
            val program = BugBountyStore.get(host.context).selectedProgram()
            val report = SafeHttpAnalyzer.analyzePastedResponse(raw, program, args.text("target"))
            return Results.done(
                "Analysis (${report.statusLine}): ${report.observations.joinToString(" ")} " +
                    "Treat findings as Potential / Needs Verification until manually proven with safe impact.",
            )
        }
    }

    private object ManageFinding : PhoneTool {
        override val name = "bugbounty_manage_finding"

        override fun declaration() = Schema.function(
            name,
            "Adds, lists, or updates findings in the selected bug bounty program's local memory. New findings always start as Potential; Confirmed requires supporting evidence.",
            Schema.string("action", "What to do.", required = true, choices = listOf("add", "list", "update_status")),
            Schema.string("title", "Short finding title (for add)."),
            Schema.string("category", "Vulnerability category (e.g., CORS, Misconfiguration, IDOR)."),
            Schema.string("asset", "In-scope domain/endpoint affected."),
            Schema.string("severity", "Severity estimate.", required = false, choices = listOf("Info", "Low", "Medium", "High", "Critical")),
            Schema.string("summary", "Factual observation / impact summary."),
            Schema.string("evidence", "Redacted evidence snippet or verification note."),
            Schema.string("finding_id", "Finding ID (for update_status)."),
            Schema.string("status", "Target status.", required = false, choices = listOf("Potential", "NeedsVerification", "Confirmed")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "Select or import a bug bounty program first.")
            return when (args.text("action")) {
                "list" -> {
                    if (program.findings.isEmpty()) return Results.done("No findings recorded yet for ${program.name}.")
                    val text = program.findings.joinToString("; ") { f ->
                        "[${f.id.take(6)}] ${f.title} (${f.severity.label}, ${f.status.label}) on ${f.asset}"
                    }
                    Results.done("Findings for ${program.name}: $text")
                }
                "add" -> {
                    val title = args.text("title")
                    val asset = args.text("asset")
                    if (title.isBlank() || asset.isBlank()) {
                        return Results.failed("missing_fields", "Provide both title and affected asset.")
                    }
                    val sev = FindingSeverity.entries.firstOrNull { it.name.equals(args.text("severity"), true) } ?: FindingSeverity.Low
                    val f = store.addFinding(
                        programId = program.id,
                        title = title,
                        category = args.text("category"),
                        asset = asset,
                        severity = sev,
                        summary = args.text("summary"),
                        evidenceNote = args.text("evidence"),
                    )
                    Results.done("Saved finding '${f.title}' as Potential (id ${f.id.take(6)}). Verify with safe evidence before confirming.")
                }
                "update_status" -> {
                    val idQuery = args.text("finding_id")
                    val match = program.findings.firstOrNull { it.id == idQuery || it.id.startsWith(idQuery) }
                        ?: return Results.failed("not_found", "Finding ID not found in ${program.name}.")
                    val targetStatus = FindingStatus.entries.firstOrNull { it.name.equals(args.text("status"), true) }
                        ?: return Results.failed("bad_status", "Choose Potential, NeedsVerification, or Confirmed.")
                    store.updateFindingStatus(program.id, match.id, targetStatus, args.text("evidence")).fold(
                        onSuccess = { Results.done("Updated '${it.title}' to ${it.status.label}.") },
                        onFailure = { Results.failed("evidence_required", it.message ?: "Could not update status.") },
                    )
                }
                else -> Results.failed("bad_action", "Unknown action.")
            }
        }
    }

    private object PrepareReport : PhoneTool {
        override val name = "bugbounty_prepare_report"

        override fun declaration() = Schema.function(
            name,
            "Generates a BugBase-ready Markdown bug report draft for a saved finding (or latest finding) in the selected program.",
            Schema.string("finding_id", "Optional finding ID prefix."),
            Schema.string("impact", "Optional refined security impact text."),
            Schema.string("remediation", "Optional remediation recommendation."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "No bug bounty program selected.")
            val q = args.text("finding_id")
            val finding = if (q.isNotBlank()) {
                program.findings.firstOrNull { it.id == q || it.id.startsWith(q) }
            } else {
                program.findings.lastOrNull()
            } ?: return Results.failed("no_finding", "Add a finding first before preparing a bug report.")
            val draft = store.generateReportDraft(program.id, finding.id, args.text("impact"), args.text("remediation"))
                ?: return Results.failed("draft_failed", "Could not generate report draft.")
            BugBountyNavigator.openDashboard()
            return Results.done("Prepared bug report draft '${draft.title}' (${draft.severity.label}) in the Bug Bounty dashboard under Report Drafts.")
        }
    }

    private object TermuxStatus : PhoneTool {
        override val name = "bugbounty_termux_status"

        override fun declaration() = Schema.function(
            name,
            "Checks whether Termux is installed, RunCommandService is available, RUN_COMMAND permission is granted, live round-trip connection state, auto-run setting, and detected tools with install instructions.",
            Schema.boolean("test_connection", "If true, sends a real read-only probe to Termux to verify connection and discover installed tools."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            TermuxBridge.loadPreferences(host.context)
            val testConn = args.optBoolean("test_connection", false)
            val probeNote = if (testConn) {
                when (val r = TermuxBridge.testConnectionAndDiscoverTools(host.context)) {
                    is TermuxDispatchResult.Sent -> "${r.message} "
                    is TermuxDispatchResult.Unavailable -> "${r.reason} ${r.setupSteps} "
                    is TermuxDispatchResult.Blocked -> "${r.reason} "
                }
            } else {
                ""
            }
            val status = TermuxBridge.environmentStatus(host.context)
            if (testConn && status.connectionState !is TermuxConnectionState.Connected) {
                BugBountyNavigator.openTermuxSshSetup()
            }
            val connText = when (val c = status.connectionState) {
                TermuxConnectionState.NotChecked -> "Not connected yet"
                TermuxConnectionState.TermuxNotInstalled -> "Termux not installed"
                TermuxConnectionState.ServiceUnavailable -> "RunCommandService missing (install Termux from F-Droid/GitHub or use SSH)"
                TermuxConnectionState.PermissionRequired -> "RUN_COMMAND permission required"
                TermuxConnectionState.Checking -> "Checking..."
                is TermuxConnectionState.Connected -> "Connected (${c.detectedCount} tool(s) detected)"
                is TermuxConnectionState.Error -> "Error: ${c.reason} (${c.setupHint})"
            }
            val installedList = status.tools.filter { it.installed }.map { it.binary }
            val missing = status.tools.filterNot { it.installed }.take(5).joinToString("; ") { "${it.binary}: ${it.installHint}" }
            val sshInfo = "${status.sshConfig.username.ifBlank { "<unset>" }}@${status.sshConfig.host}:${status.sshConfig.port}, passwordSet=${status.sshConfig.hasPassword}"
            return Results.done(
                "${probeNote}Transport=${status.transportMode.name}, SSH=($sshInfo), TermuxInstalled=${status.termuxInstalled}, " +
                    "connection=$connText, autoRunSafeRecon=${status.autoRunEnabled}. " +
                    "Detected tools: ${installedList.joinToString(", ").ifEmpty { "none detected yet — tap Connect SSH & Discover in Bug Bounty dashboard > SSH & Termux tab" }}. " +
                    "Missing hints: $missing. SSH Setup in Termux: pkg update -y && pkg install openssh -y && passwd && sshd && whoami",
            )
        }
    }

    private object TermuxRun : PhoneTool {
        override val name = "bugbounty_termux_run"

        override fun declaration() = Schema.function(
            name,
            "Runs a single scope-validated, safe read-only Termux command in background, WAITS for the real stdout/stderr/exitCode reply from Termux, and returns the redacted output so you can read it and decide the next safe command. Requires Auto-Run Safe Recon enabled in the Bug Bounty dashboard.",
            Schema.string("command", "Safe allowlisted Termux command (dig, whois, curl -I, openssl s_client, nslookup, host, jq, subfinder -rl, httpx -rl, nmap -sV -T2).", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            TermuxBridge.loadPreferences(host.context)
            val cmd = args.text("command").trim()
            if (cmd.isEmpty()) return Results.failed("empty_command", "Provide a safe Termux command to run.")
            if (!TermuxBridge.autoRunEnabled.value) {
                BugBountyNavigator.openTermuxSshSetup()
                return Results.failed(
                    "autorun_disabled",
                    "Opened SSH & Termux tab. Turn on 'Auto-Run Safe Recon' so JARVIS can run safe commands automatically and read Termux output.",
                )
            }
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "Select or import a bug bounty program policy first.")
            val (dispatch, reply) = TermuxBridge.executeAndReadOutput(
                context = host.context,
                rawCommand = cmd,
                program = program,
                rateLimiter = store.rateLimiter,
                userConfirmed = false,
            )
            return when (dispatch) {
                is TermuxDispatchResult.Blocked -> Results.failed(dispatch.code, dispatch.reason)
                is TermuxDispatchResult.Unavailable -> {
                    BugBountyNavigator.openTermuxSshSetup()
                    Results.failed("termux_unavailable", "${dispatch.reason} ${dispatch.setupSteps}")
                }
                is TermuxDispatchResult.Sent -> {
                    val out = reply?.compactSummary(1800) ?: "No reply received from Termux."
                    Results.done("Termux ran `$cmd`.\n$out")
                }
            }
        }
    }

    private object TermuxAutoChain : PhoneTool {
        override val name = "bugbounty_termux_auto_chain"

        override fun declaration() = Schema.function(
            name,
            "Runs a multi-step output-driven safe recon chain in Termux on an in-scope target (DNS -> HTTP headers -> TLS -> WHOIS -> in-scope subdomains/tech if installed). Reads real output after every step and chooses the next safe command automatically.",
            Schema.string("target", "Approved in-scope domain or HTTPS URL.", required = true),
            Schema.boolean("allow_port_scan", "Include gentle nmap -sV -T2 step if installed."),
            Schema.integer("max_steps", "Maximum number of chained steps (1 to 6)."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            TermuxBridge.loadPreferences(host.context)
            if (!TermuxBridge.autoRunEnabled.value) {
                BugBountyNavigator.openTermuxSshSetup()
                return Results.failed(
                    "autorun_disabled",
                    "Opened SSH & Termux tab. Enable 'Auto-Run Safe Recon' first.",
                )
            }
            val target = args.text("target")
            val store = BugBountyStore.get(host.context)
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "Select or import a bug bounty program policy first.")
            val allowPorts = args.optBoolean("allow_port_scan", false)
            val maxSteps = args.optInt("max_steps", 4).coerceIn(1, 6)
            val results = TermuxBridge.runAutonomousReconChain(
                context = host.context,
                target = target,
                program = program,
                store = store,
                allowPortScan = allowPorts,
                maxSteps = maxSteps,
            )
            if (results.isEmpty()) {
                return Results.failed("chain_stopped", TermuxBridge.chainStatus.value.ifBlank { "Auto-chain could not run." })
            }
            val summary = results.mapIndexed { idx, (step, res) ->
                "Step ${idx + 1} (${step.kind}: `${step.command}`)\n${res.compactSummary(500)}"
            }.joinToString("\n---\n")
            return Results.done("Completed ${results.size} real Termux recon step(s) on $target:\n$summary")
        }
    }

    private object HuntingMemory : PhoneTool {
        override val name = "bugbounty_hunting_memory"

        override fun declaration() = Schema.function(
            name,
            "Recalls OR saves persistent bug hunting memory for the active program (discovered subdomains, endpoints/assets, testing phase, hunting notes, and verification tasks) so JARVIS remembers all past hunting progress.",
            Schema.string("action", "Action to perform.", required = true, choices = listOf("summary", "save_note", "set_phase", "add_asset", "add_task", "toggle_task")),
            Schema.string("text", "Note text, phase name, endpoint/subdomain/asset, or task title."),
            Schema.string("task_id", "Task ID prefix (for toggle_task)."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val store = BugBountyStore.get(host.context)
            val action = args.text("action").ifEmpty { "summary" }
            if (action == "summary") {
                val summary = store.buildHuntingPromptContext(2400)
                return Results.done(
                    if (summary.isBlank()) {
                        "No bug hunting programs or recon memory saved yet. Open BugBase or import a program policy to start."
                    } else {
                        summary
                    },
                )
            }
            val program = store.selectedProgram()
                ?: return Results.failed("no_program", "Select or import a bug bounty program first.")
            val text = args.text("text").trim()
            return when (action) {
                "save_note" -> {
                    if (text.isEmpty()) return Results.failed("missing_text", "Provide note text to remember.")
                    store.updateProgress(program.id, noteToAppend = text)
                    Results.done("Saved hunting note for ${program.name}.")
                }
                "set_phase" -> {
                    if (text.isEmpty()) return Results.failed("missing_text", "Provide the new testing phase.")
                    store.updateProgress(program.id, phase = text)
                    Results.done("Updated ${program.name} testing phase to '$text'.")
                }
                "add_asset" -> {
                    if (text.isEmpty()) return Results.failed("missing_text", "Provide endpoint, subdomain, or asset to remember.")
                    store.recordReconObservation(program.id, customAssets = listOf(text))
                    Results.done("Remembered asset/endpoint '$text' under ${program.name}.")
                }
                "add_task" -> {
                    if (text.isEmpty()) return Results.failed("missing_text", "Provide task title to add.")
                    val t = store.addTask(program.id, text)
                    Results.done("Added verification task '${t.title}' (${t.id.take(6)}) for ${program.name}.")
                }
                "toggle_task" -> {
                    val q = args.text("task_id").ifEmpty { text }
                    val task = program.pendingTasks.firstOrNull {
                        it.id == q || it.id.startsWith(q) || it.title.equals(q, ignoreCase = true)
                    } ?: return Results.failed("not_found", "Pending task not found in ${program.name}.")
                    store.toggleTask(program.id, task.id)
                    Results.done("Toggled task '${task.title}' to ${if (!task.done) "done" else "pending"}.")
                }
                else -> Results.failed("bad_action", "Unknown action.")
            }
        }
    }

    private object ShowCommands : PhoneTool {
        override val name = "show_commands"

        override fun declaration() = Schema.function(
            name,
            "Displays runnable Termux/shell/bug-hunting commands in SEPARATE copyable cards inside chat (completely outside normal chat text, each with its own Copy button so the user can paste directly into Termux). Always use this when the user asks for commands in chat.",
            Schema.strings("commands", "List of exact runnable commands (one standalone command per item; NO prose, NO numbering, NO # comments)."),
            Schema.string("command", "Optional single runnable command if not passing commands array."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val collected = mutableListOf<String>()
            val arr = args.optJSONArray("commands")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty() && item != "null") collected += item
                }
            }
            val single = args.text("command")
            if (single.isNotEmpty()) collected += single
            if (collected.isEmpty()) {
                return Results.failed("empty_commands", "Provide at least one runnable command.")
            }
            VoiceSession.get(host.context).recordChatCommands(collected)
            return Results.done(
                "Showed ${collected.size} separate command card(s) with individual Copy buttons in chat. " +
                    "Reply briefly in plain chat text WITHOUT repeating or embedding the commands inside your reply.",
            )
        }
    }
}
