package app.shilex.android.bugbounty

import org.json.JSONArray
import org.json.JSONObject

/** Type of scope rule documented by a bug bounty program. */
enum class ScopeAssetType(val label: String) {
    Domain("Domain"),
    Wildcard("Wildcard"),
    UrlPrefix("URL Prefix"),
    Ip("IP"),
    Cidr("CIDR"),
    App("App"),
    ApiEndpoint("API Endpoint"),
}

/** One explicitly declared in-scope or out-of-scope asset rule. */
data class ScopeRule(
    val pattern: String,
    val type: ScopeAssetType = ScopeAssetType.Domain,
    val notes: String = "",
)

/** Evidence-backed lifecycle status; findings are never auto-marked [Confirmed]. */
enum class FindingStatus(val label: String) {
    Potential("Potential"),
    NeedsVerification("Needs Verification"),
    Confirmed("Confirmed"),
}

enum class FindingSeverity(val label: String) {
    Info("Info"),
    Low("Low"),
    Medium("Medium"),
    High("High"),
    Critical("Critical"),
}

data class BugBountyFinding(
    val id: String,
    val programId: String,
    val title: String,
    val category: String,
    val asset: String,
    val status: FindingStatus = FindingStatus.Potential,
    val severity: FindingSeverity = FindingSeverity.Low,
    val summary: String = "",
    val evidence: List<String> = emptyList(),
    val verificationSteps: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
)

data class EvidenceItem(
    val id: String,
    val programId: String,
    val kind: String,
    val target: String,
    val summary: String,
    val rawSnippet: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class PendingTask(
    val id: String,
    val title: String,
    val done: Boolean = false,
    val notes: String = "",
)

data class ReportDraft(
    val id: String,
    val findingId: String,
    val title: String,
    val severity: FindingSeverity,
    val asset: String,
    val impact: String,
    val stepsToReproduce: String,
    val evidenceSummary: String,
    val remediation: String,
    val markdown: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class ProgramPolicy(
    val inScope: List<ScopeRule> = emptyList(),
    val outOfScope: List<ScopeRule> = emptyList(),
    val allowedCategories: List<String> = emptyList(),
    val prohibitedTechniques: List<String> = listOf(
        "Denial of Service (DoS/DDoS)",
        "Destructive testing or data deletion",
        "Automated credential stuffing / brute-force",
        "Accessing, copying, or extracting real user data",
        "Persistence or unauthorized privilege escalation",
        "Social engineering / phishing",
    ),
    val rateLimitPerMinute: Int = 20,
    val minDelayMs: Long = 500L,
    val accountRequirements: String = "",
    val authRequirements: String = "",
    val disclosurePolicy: String = "",
    val rewardInfo: String = "",
    val specialInstructions: String = "",
    val policyVersion: String = "1",
    val policyHash: String = "",
    val policyUpdatedAtMs: Long = System.currentTimeMillis(),
    val needsRecheck: Boolean = false,
)

data class ReconMemory(
    val subdomains: List<String> = emptyList(),
    val liveHosts: List<String> = emptyList(),
    val technologies: List<String> = emptyList(),
    val openPorts: List<String> = emptyList(),
    val completedChecks: List<String> = emptyList(),
    val customAssets: List<String> = emptyList(),
)

data class BugBountyProgram(
    val id: String,
    val name: String,
    val platform: String = "BugBase",
    val profileUrl: String = "https://bugbase.ai/",
    val programUrl: String = "",
    val policy: ProgramPolicy = ProgramPolicy(),
    val testingPhase: String = "Scope Review",
    val progressNotes: String = "",
    val reconMemory: ReconMemory = ReconMemory(),
    val findings: List<BugBountyFinding> = emptyList(),
    val evidence: List<EvidenceItem> = emptyList(),
    val pendingTasks: List<PendingTask> = emptyList(),
    val reportDrafts: List<ReportDraft> = emptyList(),
    val notes: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class BugBountyStoreSnapshot(
    val selectedProgramId: String? = null,
    val programs: List<BugBountyProgram> = emptyList(),
) {
    val selectedProgram: BugBountyProgram?
        get() = selectedProgramId?.let { id -> programs.firstOrNull { it.id == id } }
}

/** Deterministic JSON encoding/decoding for per-program local persistence. */
internal object BugBountyJson {
    fun encodeSnapshot(snapshot: BugBountyStoreSnapshot): JSONObject = JSONObject().apply {
        put("selectedProgramId", snapshot.selectedProgramId ?: JSONObject.NULL)
        put("programs", JSONArray().apply { snapshot.programs.forEach { put(encodeProgram(it)) } })
    }

    fun decodeSnapshot(raw: String): BugBountyStoreSnapshot {
        val root = JSONObject(raw)
        val selected = root.optString("selectedProgramId", "").takeIf { it.isNotBlank() && it != "null" }
        val arr = root.optJSONArray("programs") ?: JSONArray()
        val list = buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(decodeProgram(it)) }
            }
        }
        val validSelected = selected?.takeIf { id -> list.any { it.id == id } } ?: list.firstOrNull()?.id
        return BugBountyStoreSnapshot(validSelected, list)
    }

    private fun encodeRule(r: ScopeRule) = JSONObject()
        .put("pattern", r.pattern)
        .put("type", r.type.name)
        .put("notes", r.notes)

    private fun decodeRule(o: JSONObject) = ScopeRule(
        pattern = o.optString("pattern", "").trim(),
        type = ScopeAssetType.entries.firstOrNull { it.name == o.optString("type") } ?: ScopeAssetType.Domain,
        notes = o.optString("notes", ""),
    )

    private fun encodePolicy(p: ProgramPolicy) = JSONObject().apply {
        put("inScope", JSONArray().apply { p.inScope.forEach { put(encodeRule(it)) } })
        put("outOfScope", JSONArray().apply { p.outOfScope.forEach { put(encodeRule(it)) } })
        put("allowedCategories", JSONArray(p.allowedCategories))
        put("prohibitedTechniques", JSONArray(p.prohibitedTechniques))
        put("rateLimitPerMinute", p.rateLimitPerMinute)
        put("minDelayMs", p.minDelayMs)
        put("accountRequirements", p.accountRequirements)
        put("authRequirements", p.authRequirements)
        put("disclosurePolicy", p.disclosurePolicy)
        put("rewardInfo", p.rewardInfo)
        put("specialInstructions", p.specialInstructions)
        put("policyVersion", p.policyVersion)
        put("policyHash", p.policyHash)
        put("policyUpdatedAtMs", p.policyUpdatedAtMs)
        put("needsRecheck", p.needsRecheck)
    }

    private fun decodePolicy(o: JSONObject?) = if (o == null) ProgramPolicy() else ProgramPolicy(
        inScope = o.optJSONArray("inScope").mapObjects(::decodeRule).filter { it.pattern.isNotBlank() },
        outOfScope = o.optJSONArray("outOfScope").mapObjects(::decodeRule).filter { it.pattern.isNotBlank() },
        allowedCategories = o.optJSONArray("allowedCategories").toStringList(),
        prohibitedTechniques = o.optJSONArray("prohibitedTechniques").toStringList(),
        rateLimitPerMinute = o.optInt("rateLimitPerMinute", 20).coerceIn(1, 120),
        minDelayMs = o.optLong("minDelayMs", 500L).coerceIn(0L, 60_000L),
        accountRequirements = o.optString("accountRequirements", ""),
        authRequirements = o.optString("authRequirements", ""),
        disclosurePolicy = o.optString("disclosurePolicy", ""),
        rewardInfo = o.optString("rewardInfo", ""),
        specialInstructions = o.optString("specialInstructions", ""),
        policyVersion = o.optString("policyVersion", "1"),
        policyHash = o.optString("policyHash", ""),
        policyUpdatedAtMs = o.optLong("policyUpdatedAtMs", 0L),
        needsRecheck = o.optBoolean("needsRecheck", false),
    )

    private fun encodeProgram(p: BugBountyProgram) = JSONObject().apply {
        put("id", p.id)
        put("name", p.name)
        put("platform", p.platform)
        put("profileUrl", p.profileUrl)
        put("programUrl", p.programUrl)
        put("policy", encodePolicy(p.policy))
        put("testingPhase", p.testingPhase)
        put("progressNotes", p.progressNotes)
        put("reconMemory", encodeReconMemory(p.reconMemory))
        put("notes", p.notes)
        put("updatedAtMs", p.updatedAtMs)
        put("findings", JSONArray().apply {
            p.findings.forEach { f ->
                put(
                    JSONObject()
                        .put("id", f.id)
                        .put("programId", f.programId)
                        .put("title", f.title)
                        .put("category", f.category)
                        .put("asset", f.asset)
                        .put("status", f.status.name)
                        .put("severity", f.severity.name)
                        .put("summary", f.summary)
                        .put("evidence", JSONArray(f.evidence))
                        .put("verificationSteps", f.verificationSteps)
                        .put("createdAtMs", f.createdAtMs)
                        .put("updatedAtMs", f.updatedAtMs),
                )
            }
        })
        put("evidence", JSONArray().apply {
            p.evidence.forEach { e ->
                put(
                    JSONObject()
                        .put("id", e.id)
                        .put("programId", e.programId)
                        .put("kind", e.kind)
                        .put("target", e.target)
                        .put("summary", e.summary)
                        .put("rawSnippet", e.rawSnippet)
                        .put("createdAtMs", e.createdAtMs),
                )
            }
        })
        put("pendingTasks", JSONArray().apply {
            p.pendingTasks.forEach { t ->
                put(JSONObject().put("id", t.id).put("title", t.title).put("done", t.done).put("notes", t.notes))
            }
        })
        put("reportDrafts", JSONArray().apply {
            p.reportDrafts.forEach { d ->
                put(
                    JSONObject()
                        .put("id", d.id)
                        .put("findingId", d.findingId)
                        .put("title", d.title)
                        .put("severity", d.severity.name)
                        .put("asset", d.asset)
                        .put("impact", d.impact)
                        .put("stepsToReproduce", d.stepsToReproduce)
                        .put("evidenceSummary", d.evidenceSummary)
                        .put("remediation", d.remediation)
                        .put("markdown", d.markdown)
                        .put("updatedAtMs", d.updatedAtMs),
                )
            }
        })
    }

    private fun decodeProgram(o: JSONObject): BugBountyProgram {
        val pid = o.optString("id")
        return BugBountyProgram(
            id = pid,
            name = o.optString("name", "Unnamed Program"),
            platform = o.optString("platform", "BugBase"),
            profileUrl = o.optString("profileUrl", "https://bugbase.ai/"),
            programUrl = o.optString("programUrl", ""),
            policy = decodePolicy(o.optJSONObject("policy")),
            testingPhase = o.optString("testingPhase", "Scope Review"),
            progressNotes = o.optString("progressNotes", ""),
            reconMemory = decodeReconMemory(o.optJSONObject("reconMemory")),
            notes = o.optString("notes", ""),
            updatedAtMs = o.optLong("updatedAtMs", 0L),
            findings = o.optJSONArray("findings").mapObjects { f ->
                BugBountyFinding(
                    id = f.optString("id"),
                    programId = f.optString("programId", pid),
                    title = f.optString("title"),
                    category = f.optString("category"),
                    asset = f.optString("asset"),
                    status = FindingStatus.entries.firstOrNull { it.name == f.optString("status") } ?: FindingStatus.Potential,
                    severity = FindingSeverity.entries.firstOrNull { it.name == f.optString("severity") } ?: FindingSeverity.Low,
                    summary = f.optString("summary"),
                    evidence = f.optJSONArray("evidence").toStringList(),
                    verificationSteps = f.optString("verificationSteps"),
                    createdAtMs = f.optLong("createdAtMs", 0L),
                    updatedAtMs = f.optLong("updatedAtMs", 0L),
                )
            },
            evidence = o.optJSONArray("evidence").mapObjects { e ->
                EvidenceItem(
                    id = e.optString("id"),
                    programId = e.optString("programId", pid),
                    kind = e.optString("kind"),
                    target = e.optString("target"),
                    summary = e.optString("summary"),
                    rawSnippet = e.optString("rawSnippet"),
                    createdAtMs = e.optLong("createdAtMs", 0L),
                )
            },
            pendingTasks = o.optJSONArray("pendingTasks").mapObjects { t ->
                PendingTask(
                    id = t.optString("id"),
                    title = t.optString("title"),
                    done = t.optBoolean("done", false),
                    notes = t.optString("notes"),
                )
            },
            reportDrafts = o.optJSONArray("reportDrafts").mapObjects { d ->
                ReportDraft(
                    id = d.optString("id"),
                    findingId = d.optString("findingId"),
                    title = d.optString("title"),
                    severity = FindingSeverity.entries.firstOrNull { it.name == d.optString("severity") } ?: FindingSeverity.Low,
                    asset = d.optString("asset"),
                    impact = d.optString("impact"),
                    stepsToReproduce = d.optString("stepsToReproduce"),
                    evidenceSummary = d.optString("evidenceSummary"),
                    remediation = d.optString("remediation"),
                    markdown = d.optString("markdown"),
                    updatedAtMs = d.optLong("updatedAtMs", 0L),
                )
            },
        )
    }

    private fun encodeReconMemory(m: ReconMemory) = JSONObject().apply {
        put("subdomains", JSONArray(m.subdomains))
        put("liveHosts", JSONArray(m.liveHosts))
        put("technologies", JSONArray(m.technologies))
        put("openPorts", JSONArray(m.openPorts))
        put("completedChecks", JSONArray(m.completedChecks))
        put("customAssets", JSONArray(m.customAssets))
    }

    private fun decodeReconMemory(o: JSONObject?) = if (o == null) ReconMemory() else ReconMemory(
        subdomains = o.optJSONArray("subdomains").toStringList(),
        liveHosts = o.optJSONArray("liveHosts").toStringList(),
        technologies = o.optJSONArray("technologies").toStringList(),
        openPorts = o.optJSONArray("openPorts").toStringList(),
        completedChecks = o.optJSONArray("completedChecks").toStringList(),
        customAssets = o.optJSONArray("customAssets").toStringList(),
    )

    private fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T): List<T> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) {
                optJSONObject(i)?.let { add(transform(it)) }
            }
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (i in 0 until length()) {
                val s = optString(i, "").trim()
                if (s.isNotEmpty() && s != "null") add(s)
            }
        }
    }
}
