package app.shilex.android.bugbounty

import android.content.Context
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Isolated per-program persistent local memory stored inside app-private storage (`filesDir/bugbounty/`).
 * Never stores passwords, cookies, or session tokens. Detects policy hash changes and flags
 * [ProgramPolicy.needsRecheck] so stale scopes cannot silently authorize testing.
 */
class BugBountyStore(private val storageFile: File) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<BugBountyStoreSnapshot> = _snapshot.asStateFlow()

    val rateLimiter = RateLimitTracker()

    fun current(): BugBountyStoreSnapshot = _snapshot.value

    fun selectedProgram(): BugBountyProgram? = _snapshot.value.selectedProgram

    fun selectProgram(programId: String): BugBountyProgram? = mutate { snap ->
        if (snap.programs.none { it.id == programId }) return@mutate snap
        snap.copy(selectedProgramId = programId)
    }.selectedProgram

    fun importOrUpdateProgram(
        rawPolicyText: String,
        explicitName: String = "",
        platform: String = "BugBase",
        programUrl: String = "",
        profileUrl: String = "https://bugbase.ai/",
    ): Pair<BugBountyProgram, Boolean> {
        val (parsedName, parsedPolicy) = BugBasePolicyParser.parse(rawPolicyText, explicitName, programUrl)
        var policyChanged = false
        val updatedSnap = mutate { snap ->
            val existing = snap.programs.firstOrNull { p ->
                (programUrl.isNotBlank() && p.programUrl.equals(programUrl, ignoreCase = true)) ||
                    p.name.equals(parsedName, ignoreCase = true)
            }
            if (existing == null) {
                val created = BugBountyProgram(
                    id = UUID.randomUUID().toString(),
                    name = parsedName,
                    platform = platform.ifBlank { "BugBase" },
                    profileUrl = profileUrl.ifBlank { "https://bugbase.ai/" },
                    programUrl = programUrl.trim(),
                    policy = parsedPolicy.copy(needsRecheck = false),
                    testingPhase = if (parsedPolicy.inScope.isEmpty()) "Scope Review Required" else "Ready for Recon",
                    updatedAtMs = System.currentTimeMillis(),
                )
                snap.copy(
                    selectedProgramId = created.id,
                    programs = snap.programs + created,
                )
            } else {
                val prevHash = existing.policy.policyHash.ifBlank { BugBasePolicyParser.computePolicyHash(existing.policy) }
                val newHash = parsedPolicy.policyHash
                policyChanged = prevHash != newHash
                val nextVersion = if (policyChanged) {
                    ((existing.policy.policyVersion.toIntOrNull() ?: 1) + 1).toString()
                } else {
                    existing.policy.policyVersion
                }
                val updated = existing.copy(
                    name = parsedName,
                    platform = platform.ifBlank { existing.platform },
                    profileUrl = profileUrl.ifBlank { existing.profileUrl },
                    programUrl = programUrl.ifBlank { existing.programUrl },
                    policy = parsedPolicy.copy(
                        policyVersion = nextVersion,
                        policyHash = newHash,
                        policyUpdatedAtMs = System.currentTimeMillis(),
                        needsRecheck = policyChanged,
                    ),
                    updatedAtMs = System.currentTimeMillis(),
                )
                snap.copy(
                    selectedProgramId = updated.id,
                    programs = snap.programs.map { if (it.id == updated.id) updated else it },
                )
            }
        }
        return updatedSnap.selectedProgram!! to policyChanged
    }

    fun upsertProgram(program: BugBountyProgram): BugBountyProgram {
        val withHash = program.copy(
            policy = program.policy.copy(
                policyHash = program.policy.policyHash.ifBlank { BugBasePolicyParser.computePolicyHash(program.policy) },
            ),
            updatedAtMs = System.currentTimeMillis(),
        )
        mutate { snap ->
            val exists = snap.programs.any { it.id == withHash.id }
            val next = if (exists) {
                snap.programs.map { if (it.id == withHash.id) withHash else it }
            } else {
                snap.programs + withHash
            }
            snap.copy(selectedProgramId = withHash.id, programs = next)
        }
        return withHash
    }

    /** Clears [ProgramPolicy.needsRecheck] only after the user reviews the updated scope. */
    fun confirmPolicyReviewed(programId: String): Boolean {
        var found = false
        mutate { snap ->
            snap.copy(
                programs = snap.programs.map { p ->
                    if (p.id == programId) {
                        found = true
                        p.copy(
                            policy = p.policy.copy(needsRecheck = false),
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        p
                    }
                },
            )
        }
        return found
    }

    fun flagPolicyForRecheck(programId: String) {
        mutate { snap ->
            snap.copy(
                programs = snap.programs.map { p ->
                    if (p.id == programId) {
                        p.copy(
                            policy = p.policy.copy(needsRecheck = true),
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        p
                    }
                },
            )
        }
    }

    fun deleteProgram(programId: String) {
        rateLimiter.reset(programId)
        mutate { snap ->
            val remaining = snap.programs.filterNot { it.id == programId }
            val nextSelected = if (snap.selectedProgramId == programId) remaining.firstOrNull()?.id else snap.selectedProgramId
            snap.copy(selectedProgramId = nextSelected, programs = remaining)
        }
    }

    fun updateProgress(
        programId: String,
        phase: String? = null,
        noteToAppend: String? = null,
        replaceNotes: String? = null,
    ) {
        mutateProgram(programId) { p ->
            val nextNotes = when {
                replaceNotes != null -> SecretRedactor.redact(replaceNotes.trim())
                !noteToAppend.isNullOrBlank() -> {
                    val safe = SecretRedactor.redact(noteToAppend.trim())
                    if (p.progressNotes.isBlank()) safe else "${p.progressNotes}\n$safe"
                }
                else -> p.progressNotes
            }
            p.copy(
                testingPhase = phase?.trim()?.takeIf { it.isNotEmpty() } ?: p.testingPhase,
                progressNotes = nextNotes,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun recordReconObservation(
        programId: String,
        subdomains: Collection<String> = emptyList(),
        liveHosts: Collection<String> = emptyList(),
        technologies: Collection<String> = emptyList(),
        openPorts: Collection<String> = emptyList(),
        completedChecks: Collection<String> = emptyList(),
        customAssets: Collection<String> = emptyList(),
    ) {
        mutateProgram(programId) { p ->
            val cur = p.reconMemory
            val nextMem = ReconMemory(
                subdomains = mergeDistinctCapped(cur.subdomains, subdomains, 150),
                liveHosts = mergeDistinctCapped(cur.liveHosts, liveHosts, 100),
                technologies = mergeDistinctCapped(cur.technologies, technologies, 60),
                openPorts = mergeDistinctCapped(cur.openPorts, openPorts, 60),
                completedChecks = mergeDistinctCapped(cur.completedChecks, completedChecks, 50),
                customAssets = mergeDistinctCapped(cur.customAssets, customAssets, 80),
            )
            p.copy(reconMemory = nextMem, updatedAtMs = System.currentTimeMillis())
        }
    }

    fun recordHttpReport(programId: String, report: HttpAnalysisReport) {
        val techClean = report.technologies.map { it.trim() }.filter { it.isNotEmpty() }
        recordReconObservation(
            programId = programId,
            liveHosts = listOf("${report.target} (${report.statusLine})"),
            technologies = techClean,
            completedChecks = listOf("HTTP/TLS check: ${report.target} (${report.statusLine})"),
        )
    }

    fun recordTermuxOutput(programId: String, rawCommand: String, result: TermuxExecutionResult) {
        val program = _snapshot.value.programs.firstOrNull { it.id == programId } ?: return
        val tokens = ScopeProtectionEngine.tokenize(rawCommand.trim())
        val binary = tokens.firstOrNull()?.substringAfterLast('/')?.lowercase().orEmpty()
        val combined = SecretRedactor.redact("${result.stdout}\n${result.stderr}")

        val foundSubs = linkedSetOf<String>()
        val foundHosts = linkedSetOf<String>()
        val foundTech = linkedSetOf<String>()
        val foundPorts = linkedSetOf<String>()

        if (binary in setOf("subfinder", "dig", "host", "nslookup")) {
            DOMAIN_EXTRACT_REGEX.findAll(combined).forEach { m ->
                val dom = m.value.lowercase().trimEnd('.')
                if (ScopeProtectionEngine.validateTarget(dom, program) !is ScopeVerdict.Blocked) {
                    foundSubs += dom
                }
            }
        }
        if (binary in setOf("httpx", "curl")) {
            URL_EXTRACT_REGEX.findAll(combined).forEach { m ->
                val u = m.value.trimEnd('.', ',', ';')
                if (ScopeProtectionEngine.validateTarget(u, program) !is ScopeVerdict.Blocked) {
                    foundHosts += u
                }
            }
            for (line in combined.lineSequence()) {
                val trim = line.trim()
                val lower = trim.lowercase()
                if (lower.startsWith("server:") || lower.startsWith("x-powered-by:")) {
                    foundTech += trim.take(80)
                }
                if (binary == "httpx" && trim.startsWith("http", ignoreCase = true)) {
                    foundHosts += trim.take(160)
                    Regex("""\[([^\]]+)]""").findAll(trim).forEach { bm ->
                        val inner = bm.groupValues[1].trim()
                        if (inner.isNotEmpty() && inner.none { it.isDigit() && inner.length <= 3 }) {
                            foundTech += inner.take(80)
                        }
                    }
                }
            }
        }
        if (binary == "nmap") {
            PORT_LINE_REGEX.findAll(combined).forEach { m ->
                foundPorts += m.value.trim().replace(Regex("""\s+"""), " ")
            }
        }

        val checkSummary = if (binary.isNotBlank()) {
            "$binary: ${rawCommand.take(70)} (exit ${result.exitCode})"
        } else {
            rawCommand.take(70)
        }
        recordReconObservation(
            programId = programId,
            subdomains = foundSubs,
            liveHosts = foundHosts,
            technologies = foundTech,
            openPorts = foundPorts,
            completedChecks = listOf(checkSummary),
        )
    }

    /** Builds a compact, secret-redacted bug hunting memory summary for JARVIS live prompts. */
    fun buildHuntingPromptContext(maxChars: Int = 1800): String {
        val snap = _snapshot.value
        if (snap.programs.isEmpty()) return ""
        val active = snap.selectedProgram
        val text = buildString {
            appendLine("Saved Bug Bounty programs (${snap.programs.size}):")
            snap.programs.take(6).forEach { p ->
                val mark = if (p.id == active?.id) " [ACTIVE]" else ""
                appendLine("- ${p.name}$mark (${p.platform}, phase=${p.testingPhase}, inScope=${p.policy.inScope.size}, findings=${p.findings.size})")
            }
            if (active != null) {
                appendLine("Active program details — ${active.name}:")
                if (active.programUrl.isNotBlank()) appendLine("- URL: ${active.programUrl}")
                if (active.policy.needsRecheck) appendLine("- WARNING: Policy changed, scope re-check required before testing.")
                appendLine("- In-scope: ${active.policy.inScope.take(10).joinToString(", ") { it.pattern }.ifEmpty { "none" }}")
                if (active.policy.outOfScope.isNotEmpty()) {
                    appendLine("- Out-of-scope: ${active.policy.outOfScope.take(8).joinToString(", ") { it.pattern }}")
                }
                val mem = active.reconMemory
                if (mem.subdomains.isNotEmpty()) {
                    appendLine("- Discovered subdomains (${mem.subdomains.size}): ${mem.subdomains.take(10).joinToString(", ")}")
                }
                if (mem.liveHosts.isNotEmpty()) {
                    appendLine("- Live hosts/URLs (${mem.liveHosts.size}): ${mem.liveHosts.take(8).joinToString(", ")}")
                }
                if (mem.technologies.isNotEmpty()) {
                    appendLine("- Detected tech: ${mem.technologies.take(8).joinToString(", ")}")
                }
                if (mem.openPorts.isNotEmpty()) {
                    appendLine("- Open ports: ${mem.openPorts.take(8).joinToString("; ")}")
                }
                if (mem.customAssets.isNotEmpty()) {
                    appendLine("- Noted endpoints/assets: ${mem.customAssets.take(10).joinToString(", ")}")
                }
                if (mem.completedChecks.isNotEmpty()) {
                    appendLine("- Already checked (${mem.completedChecks.size}): ${mem.completedChecks.takeLast(5).joinToString(" | ")}")
                }
                if (active.progressNotes.isNotBlank()) {
                    appendLine("- Hunting notes: ${active.progressNotes.take(260)}")
                }
                val openTasks = active.pendingTasks.filterNot { it.done }
                if (openTasks.isNotEmpty()) {
                    appendLine("- Pending tasks (${openTasks.size}): ${openTasks.take(6).joinToString("; ") { it.title }}")
                }
                if (active.findings.isNotEmpty()) {
                    appendLine("- Findings (${active.findings.size}): ${active.findings.take(6).joinToString("; ") { "${it.title} [${it.severity.label}/${it.status.label}] on ${it.asset}" }}")
                }
            }
        }.trim()
        return SecretRedactor.redact(text).take(maxChars)
    }

    private fun mergeDistinctCapped(existing: List<String>, additions: Collection<String>, cap: Int): List<String> {
        if (additions.isEmpty()) return existing
        val map = linkedMapOf<String, String>()
        existing.forEach { item ->
            val clean = SecretRedactor.redact(item.trim())
            if (clean.isNotEmpty()) map[clean.lowercase()] = clean
        }
        additions.forEach { item ->
            val clean = SecretRedactor.redact(item.trim())
            if (clean.isNotEmpty()) map.putIfAbsent(clean.lowercase(), clean)
        }
        return map.values.toList().takeLast(cap)
    }

    fun addFinding(
        programId: String,
        title: String,
        category: String,
        asset: String,
        severity: FindingSeverity = FindingSeverity.Low,
        summary: String = "",
        evidenceNote: String = "",
        verificationSteps: String = "",
    ): BugBountyFinding {
        val safeSummary = SecretRedactor.redact(summary.trim())
        val safeEvidence = evidenceNote.trim().takeIf { it.isNotEmpty() }?.let(SecretRedactor::redact)
        val finding = BugBountyFinding(
            id = UUID.randomUUID().toString(),
            programId = programId,
            title = title.trim(),
            category = category.trim().ifEmpty { "General Security" },
            asset = asset.trim(),
            // Never auto-mark as Confirmed on creation.
            status = FindingStatus.Potential,
            severity = severity,
            summary = safeSummary,
            evidence = listOfNotNull(safeEvidence),
            verificationSteps = SecretRedactor.redact(verificationSteps.trim()),
        )
        mutateProgram(programId) { p ->
            p.copy(findings = p.findings + finding, updatedAtMs = System.currentTimeMillis())
        }
        return finding
    }

    /** Updates finding status; enforces evidence requirement before allowing [FindingStatus.Confirmed]. */
    fun updateFindingStatus(
        programId: String,
        findingId: String,
        newStatus: FindingStatus,
        additionalEvidence: String = "",
    ): Result<BugBountyFinding> {
        var result: Result<BugBountyFinding> = Result.failure(IllegalArgumentException("Finding not found."))
        val safeExtra = additionalEvidence.trim().takeIf { it.isNotEmpty() }?.let(SecretRedactor::redact)
        mutateProgram(programId) { p ->
            p.copy(
                findings = p.findings.map { f ->
                    if (f.id != findingId) {
                        f
                    } else {
                        val mergedEvidence = if (safeExtra != null) f.evidence + safeExtra else f.evidence
                        if (newStatus == FindingStatus.Confirmed && mergedEvidence.isEmpty()) {
                            result = Result.failure(
                                IllegalStateException("Cannot mark finding as Confirmed without supporting evidence."),
                            )
                            f
                        } else {
                            val updated = f.copy(
                                status = newStatus,
                                evidence = mergedEvidence,
                                updatedAtMs = System.currentTimeMillis(),
                            )
                            result = Result.success(updated)
                            updated
                        }
                    }
                },
                updatedAtMs = System.currentTimeMillis(),
            )
        }
        return result
    }

    fun deleteFinding(programId: String, findingId: String) {
        mutateProgram(programId) { p ->
            p.copy(
                findings = p.findings.filterNot { it.id == findingId },
                reportDrafts = p.reportDrafts.filterNot { it.findingId == findingId },
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun addEvidence(programId: String, kind: String, target: String, summary: String, rawSnippet: String): EvidenceItem {
        val item = EvidenceItem(
            id = UUID.randomUUID().toString(),
            programId = programId,
            kind = kind.trim(),
            target = target.trim(),
            summary = SecretRedactor.redact(summary.trim()),
            rawSnippet = SecretRedactor.redact(rawSnippet.trim()).take(4000),
        )
        mutateProgram(programId) { p ->
            val capped = (listOf(item) + p.evidence).take(50)
            p.copy(evidence = capped, updatedAtMs = System.currentTimeMillis())
        }
        return item
    }

    fun addTask(programId: String, title: String, notes: String = ""): PendingTask {
        val task = PendingTask(id = UUID.randomUUID().toString(), title = title.trim(), done = false, notes = notes.trim())
        mutateProgram(programId) { p ->
            p.copy(pendingTasks = p.pendingTasks + task, updatedAtMs = System.currentTimeMillis())
        }
        return task
    }

    fun toggleTask(programId: String, taskId: String) {
        mutateProgram(programId) { p ->
            p.copy(
                pendingTasks = p.pendingTasks.map { if (it.id == taskId) it.copy(done = !it.done) else it },
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun deleteTask(programId: String, taskId: String) {
        mutateProgram(programId) { p ->
            p.copy(pendingTasks = p.pendingTasks.filterNot { it.id == taskId }, updatedAtMs = System.currentTimeMillis())
        }
    }

    fun generateReportDraft(
        programId: String,
        findingId: String,
        impact: String = "",
        remediation: String = "",
    ): ReportDraft? {
        val program = _snapshot.value.programs.firstOrNull { it.id == programId } ?: return null
        val finding = program.findings.firstOrNull { it.id == findingId } ?: return null
        val impactText = impact.ifBlank { finding.summary.ifBlank { "Describe realistic security impact for this authorized asset." } }
        val stepsText = finding.verificationSteps.ifBlank { "1. Visit ${finding.asset}\n2. Reproduce safely without affecting other users\n3. Observe behavior and capture evidence" }
        val evidenceText = if (finding.evidence.isNotEmpty()) {
            finding.evidence.joinToString("\n") { "- $it" }
        } else {
            "- Attach redacted request/response evidence before submission."
        }
        val remText = remediation.ifBlank { "Apply least-privilege validation, secure configuration headers, and defense-in-depth controls." }
        val markdown = buildString {
            appendLine("# ${finding.title}")
            appendLine()
            appendLine("- **Program:** ${program.name} (${program.platform})")
            appendLine("- **Asset:** `${finding.asset}`")
            appendLine("- **Category:** ${finding.category}")
            appendLine("- **Severity:** ${finding.severity.label}")
            appendLine("- **Status:** ${finding.status.label}")
            appendLine()
            appendLine("## Summary & Impact")
            appendLine(SecretRedactor.redact(impactText))
            appendLine()
            appendLine("## Steps to Reproduce")
            appendLine(SecretRedactor.redact(stepsText))
            appendLine()
            appendLine("## Evidence")
            appendLine(SecretRedactor.redact(evidenceText))
            appendLine()
            appendLine("## Remediation")
            appendLine(SecretRedactor.redact(remText))
        }.trim()
        val draft = ReportDraft(
            id = UUID.randomUUID().toString(),
            findingId = finding.id,
            title = finding.title,
            severity = finding.severity,
            asset = finding.asset,
            impact = impactText,
            stepsToReproduce = stepsText,
            evidenceSummary = evidenceText,
            remediation = remText,
            markdown = markdown,
        )
        mutateProgram(programId) { p ->
            val withoutOld = p.reportDrafts.filterNot { it.findingId == finding.id }
            p.copy(reportDrafts = listOf(draft) + withoutOld, updatedAtMs = System.currentTimeMillis())
        }
        return draft
    }

    private fun mutateProgram(programId: String, transform: (BugBountyProgram) -> BugBountyProgram) {
        mutate { snap ->
            snap.copy(programs = snap.programs.map { if (it.id == programId) transform(it) else it })
        }
    }

    private fun mutate(transform: (BugBountyStoreSnapshot) -> BugBountyStoreSnapshot): BugBountyStoreSnapshot = synchronized(lock) {
        val next = transform(_snapshot.value)
        persistToDisk(next)
        _snapshot.value = next
        next
    }

    private fun loadFromDisk(): BugBountyStoreSnapshot {
        if (!storageFile.exists()) return BugBountyStoreSnapshot()
        return runCatching { BugBountyJson.decodeSnapshot(storageFile.readText()) }
            .getOrElse { BugBountyStoreSnapshot() }
    }

    private fun persistToDisk(snapshot: BugBountyStoreSnapshot) {
        runCatching {
            storageFile.parentFile?.mkdirs()
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(BugBountyJson.encodeSnapshot(snapshot).toString(2))
            if (!tmp.renameTo(storageFile)) {
                tmp.copyTo(storageFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    companion object {
        private val DOMAIN_EXTRACT_REGEX = Regex("""\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?){1,}\b""", RegexOption.IGNORE_CASE)
        private val URL_EXTRACT_REGEX = Regex("""https?://[^\s,;)>"']+""", RegexOption.IGNORE_CASE)
        private val PORT_LINE_REGEX = Regex("""(?m)^\d{1,5}/(?:tcp|udp)\s+open\s+[^\r\n]{1,60}""")

        @Volatile private var instance: BugBountyStore? = null

        fun get(context: Context): BugBountyStore =
            instance ?: synchronized(this) {
                instance ?: BugBountyStore(
                    File(context.applicationContext.filesDir, "bugbounty/programs.json"),
                ).also { instance = it }
            }
    }
}
