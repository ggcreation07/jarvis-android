package app.shilex.android.bugbounty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.shilex.android.Diag

/** Receives optional stdout/stderr callbacks from Termux RUN_COMMAND executions. */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_COMMAND_LABEL).orEmpty()
        val bundle = intent.getBundleExtra("result") ?: return
        val stdout = bundle.getString("stdout").orEmpty()
        val stderr = bundle.getString("stderr").orEmpty()
        val exitCode = bundle.getInt("exitCode", -1)
        Diag.i("termux: cmd='$label' exit=$exitCode stdoutLen=${stdout.length}")

        if (label == "tool-discovery") {
            TermuxBridge.updateDiscoveredToolsFromOutput(stdout)
            return
        }
        val store = BugBountyStore.get(context)
        val program = store.selectedProgram() ?: return
        val combined = buildString {
            if (stdout.isNotBlank()) appendLine(stdout.trim())
            if (stderr.isNotBlank()) appendLine("[stderr] ${stderr.trim()}")
        }.trim()
        if (combined.isNotEmpty()) {
            store.addEvidence(
                programId = program.id,
                kind = "Termux ($label)",
                target = label,
                summary = "Exit code $exitCode from authorized Termux command.",
                rawSnippet = SecretRedactor.redact(combined),
            )
        }
    }

    companion object {
        const val EXTRA_COMMAND_LABEL = "jarvis_termux_cmd_label"
    }
}
