package app.shilex.android.bugbounty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.shilex.android.Diag

/**
 * Receives real stdout/stderr/exitCode/plugin-error callbacks from Termux RUN_COMMAND executions,
 * updates [TermuxBridge] live connection state & awaiting coroutines, and saves redacted evidence.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val label = intent.getStringExtra(EXTRA_COMMAND_LABEL).orEmpty()
        val requestId = intent.getIntExtra(EXTRA_REQUEST_ID, -1)
        if (requestId <= 0) {
            Diag.w("termux: ignored callback with invalid requestId=$requestId")
            return
        }
        val bundle = intent.getBundleExtra("result")
        val stdout = bundle?.getString("stdout").orEmpty()
        val stderr = bundle?.getString("stderr").orEmpty()
        val exitCode = bundle?.getInt("exitCode", -1) ?: -1
        val errCode = bundle?.getInt("err", 0) ?: -1
        val errMsg = bundle?.getString("errmsg").orEmpty()

        Diag.i("termux: id=$requestId cmd='$label' exit=$exitCode err=$errCode stdoutLen=${stdout.length} stderrLen=${stderr.length}")

        val execResult = TermuxExecutionResult(
            requestId = requestId,
            command = label,
            stdout = stdout,
            stderr = stderr,
            exitCode = exitCode,
            pluginErrCode = errCode,
            pluginErrMessage = if (bundle == null && errMsg.isBlank()) "Termux returned an empty result bundle." else errMsg,
        )
        TermuxBridge.onCommandResult(requestId, label, execResult)

        if (label == "tool-discovery" || execResult.isPluginFailure) return

        val store = BugBountyStore.get(context)
        val program = store.selectedProgram() ?: return
        val combined = buildString {
            if (stdout.isNotBlank()) appendLine(stdout.trim())
            if (stderr.isNotBlank()) appendLine("[stderr] ${stderr.trim()}")
        }.trim()
        if (combined.isNotEmpty()) {
            store.addEvidence(
                programId = program.id,
                kind = "Termux (${label.take(40)})",
                target = label,
                summary = "Exit code $exitCode from authorized Termux command.",
                rawSnippet = SecretRedactor.redact(combined),
            )
        }
    }

    companion object {
        const val EXTRA_COMMAND_LABEL = "jarvis_termux_cmd_label"
        const val EXTRA_REQUEST_ID = "jarvis_termux_request_id"
    }
}
