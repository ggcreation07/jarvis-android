package app.shilex.android.tools

import app.shilex.android.Branding
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.notify.BusyCallManager
import app.shilex.android.notify.IncomingFormatter
import app.shilex.android.notify.IncomingMonitor
import app.shilex.android.notify.MessageWatch
import app.shilex.android.notify.NotificationClassifier
import app.shilex.android.notify.NotificationWatch
import app.shilex.android.notify.Replies
import app.shilex.android.notify.Triage
import kotlinx.coroutines.delay
import org.json.JSONObject

/** "What did I miss?": recent notifications, sorted by [Triage] before the model sees them. */
object NotifyTools {
    fun all(): List<PhoneTool> = listOf(NotificationsCheck, WatchMessages, ReplyPrepare, ReplySend, CallControl, ReadLatestMessage)

    /** Step 1 of a hands-free reply: nothing is sent; the result is the line to read back. */
    private object ReplyPrepare : PhoneTool {
        override val name = "reply_prepare"

        override fun declaration() = Schema.function(
            name,
            "Prepares a reply to an incoming message without opening the app. " +
                "Pass reply_id from notifications_check or read_latest_message, or omit reply_id to reply to the latest message. " +
                "Sends nothing: read the returned line back to the user word for word and wait for their answer.",
            Schema.integer("reply_id", "The N from [reply N], or omit to target the latest incoming message."),
            Schema.string("text", "The reply exactly as the user said it.", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val text = args.text("text").take(MAX_REPLY).ifEmpty { return Results.failed("no_text", "Ask what to reply.") }
            val requestedId = args.optInt("reply_id", 0)
            val id = if (requestedId > 0) requestedId else (IncomingMonitor.latestReplyId() ?: 0)
            val line = if (id > 0) Replies.prepare(id, text, System.currentTimeMillis()) else null
            if (line == null) {
                val latest = IncomingMonitor.latestMessage()
                if (latest != null) {
                    return Results.failed(
                        "no_chat",
                        "Notification inline reply isn't available for ${latest.sender} on ${latest.app}. " +
                            "Use whatsapp_send or sms_send with name=\"${latest.sender}\" instead.",
                    )
                }
                return Results.failed("no_chat", "That message can't be answered from here any more. Offer to open the chat.")
            }
            return Results.done("Say exactly: $line Then wait. Only if the user's answer is yes, call reply_send.")
        }
    }

    /** Step 2: sends only if the user's own words after the read-back were a clear yes. */
    private object ReplySend : PhoneTool {
        override val name = "reply_send"

        override fun declaration() = Schema.function(
            name,
            "Sends the reply prepared by reply_prepare, after the user answered yes. The phone checks their words itself.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject =
            when (val outcome = Replies.send(host.context, System.currentTimeMillis())) {
                is Replies.Outcome.Sent -> Results.done("Sent to ${outcome.who} on ${outcome.app}.")
                is Replies.Outcome.Refused -> Results.failed("not_sent", outcome.why)
            }
    }

    /** Answer, reject, or end an incoming or active call (cellular or WhatsApp/VoIP). */
    private object CallControl : PhoneTool {
        override val name = "call_control"

        override fun declaration() = Schema.function(
            name,
            "Answers, answers and talks on speakerphone for a busy user, exits busy-call persona back to the owner, rejects, or ends a ringing or active phone or WhatsApp/VoIP call. " +
                "Use action=\"answer\" to pick up, action=\"answer_and_talk\" to answer and talk to the caller on the user's behalf, action=\"exit_busy_mode\" if the owner takes over or the call was not actually answered, or action=\"reject\" / \"end\" to decline/cut.",
            Schema.string("action", "Call action to perform.", required = true, choices = listOf("answer", "answer_and_talk", "exit_busy_mode", "reject", "end")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val action = args.text("action").lowercase()
            if (action == "exit_busy_mode") {
                BusyCallManager.abortBusyModeToOwner(host.context, "Exited busy-call mode back to owner.")
                VoiceSession.get(host.context).exitBusyCallToOwner(
                    "The owner took over or reported the call was not answered. Drop caller mode immediately, apologize honestly in one short sentence, and talk normally to the owner.",
                )
                return Results.done("Exited busy-call mode. Talk normally to the phone owner now.")
            }
            val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                when (action) {
                    "answer" -> IncomingMonitor.answerCall(host.context)
                    "answer_and_talk" -> BusyCallManager.handleCall(host.context, answerFirst = true)
                    "reject", "end" -> {
                        if (BusyCallManager.isHandlingCall) {
                            val session = VoiceSession.get(host.context)
                            var waited = 0
                            while (session.isSpeakerAudible() && waited < GOODBYE_WAIT_MS) {
                                delay(150L)
                                waited += 150
                            }
                        }
                        IncomingMonitor.rejectCall(host.context)
                    }
                    else -> null
                }
            } ?: return Results.failed("bad_action", "Ask whether to answer, answer and talk, or reject the call.")
            return when (outcome) {
                is IncomingMonitor.CallOutcome.Done -> Results.done(outcome.message)
                is IncomingMonitor.CallOutcome.NeedsPermission -> {
                    host.requestPermission(outcome.permission)
                    Results.needsPermission("Phone calls")
                }
                is IncomingMonitor.CallOutcome.Failed -> Results.failed("no_call", outcome.message)
            }
        }
    }

    /** Reads aloud the latest incoming message (optionally from a named sender). */
    private object ReadLatestMessage : PhoneTool {
        override val name = "read_latest_message"

        override fun declaration() = Schema.function(
            name,
            "Gets the full text and reply_id of the latest incoming message or notification (optionally from a specific sender or app) " +
                "so JARVIS can read it aloud directly WITHOUT opening any app.",
            Schema.string("sender", "Optional sender or app name if the user asked for a specific person's or app's notification."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            if (!NotificationWatch.allowed(host.context)) return noAccess()
            val sender = args.text("sender")
            val entry = IncomingMonitor.latestMessage(sender)
            if (entry != null) {
                IncomingMonitor.markRead(entry.id)
                val line = IncomingFormatter.readMessageText(
                    sender = entry.sender,
                    app = entry.app,
                    text = entry.text,
                    isCode = entry.isCode,
                    eventType = entry.eventType,
                )
                val replyHint = entry.replyId?.let { " [reply_id=$it]" } ?: ""
                return Results.done("Read this aloud directly in 1 short sentence (do NOT open any app): $line$replyHint")
            }
            val q = sender.trim().lowercase()
            val fallback = NotificationWatch.since(System.currentTimeMillis() - DEFAULT_HOURS * HOUR_MS)
                .filter { it.packageName != host.context.packageName && it.packageName !in setOf("android", "com.android.systemui") }
                .lastOrNull {
                    (it.title.isNotBlank() || it.text.isNotBlank()) &&
                        (q.isEmpty() || q in it.title.lowercase() || q in it.app.lowercase() || q in it.text.lowercase())
                }
                ?: return Results.failed("no_message", "No recent notification or message found. Say so directly in one short sentence; do NOT open any app.")
            val classified = NotificationClassifier.classify(fallback)
            val line = NotificationClassifier.readAloud(
                type = classified.type,
                actor = classified.actor,
                app = fallback.app,
                text = fallback.text,
                isCode = Triage.classify(fallback).kind == Triage.Kind.Code,
            )
            return Results.done("Read this aloud directly in 1 short sentence (do NOT open any app, do NOT say it came from Jarvis): $line")
        }
    }

    private fun noAccess() = Results.failed(
        "no_access",
        "${Branding.ASSISTANT_NAME} can't see notifications yet. Tell the user to turn on " +
            "Notification access in ${Branding.ASSISTANT_NAME} → Settings → Notifications.",
    )

    /** The "watch my messages" scene, see [MessageWatch]. */
    private object WatchMessages : PhoneTool {
        override val name = "watch_messages"

        override fun declaration() = Schema.function(
            name,
            "Starts or stops watching messages: for a while the phone stays quiet and says out loud only " +
                "who messaged or called (never what), and warns about links from unknown numbers. For 'keep an " +
                "eye on my messages', 'tell me if someone texts', 'stop watching'.",
            Schema.integer("minutes", "How long to watch; default 60, at most 180; 0 stops."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val minutes = args.optInt("minutes", DEFAULT_WATCH_MIN).coerceIn(0, MAX_WATCH_MIN)
            if (minutes == 0) {
                MessageWatch.stop()
                return Results.done("Stopped watching messages.")
            }
            if (!NotificationWatch.allowed(host.context)) return noAccess()
            MessageWatch.start(minutes)
            val until = java.time.LocalTime.now().plusMinutes(minutes.toLong()).format(java.time.format.DateTimeFormatter.ofPattern("h:mm a"))
            return Results.done(
                "Watching until $until. The phone will say who messaged or called, not what; it stays quiet on silent " +
                    "or vibrate, and for groups and offers.",
            )
        }
    }

    private object NotificationsCheck : PhoneTool {
        override val name = "notifications_check"

        override fun declaration() = Schema.function(
            name,
            "What the user missed: messages and calls from people (name first), suspicious links, " +
                "codes (digits hidden) and a count of quiet ones (groups, offers). For 'what did I miss', " +
                "'any messages'.",
            Schema.integer("hours", "How far back to look; default 3, at most 12."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            if (!NotificationWatch.allowed(host.context)) return noAccess()
            val hours = args.optInt("hours", DEFAULT_HOURS).coerceIn(1, MAX_HOURS)
            val since = System.currentTimeMillis() - hours * HOUR_MS
            val items = Triage.sort(NotificationWatch.since(since), host.context.packageName)
            Diag.i("notifications: ${items.size} sorted, ${items.count { it.kind == Triage.Kind.Needs }} need the user")
            return Results.done(
                "Last $hours h (name the REAL app for each item, NEVER say from Jarvis, read briefly without opening any app):\n" +
                    Triage.summary(items),
            )
        }
    }

    private const val DEFAULT_HOURS = 3
    private const val DEFAULT_WATCH_MIN = 60
    private const val MAX_WATCH_MIN = 180
    private const val MAX_REPLY = 500
    private const val MAX_HOURS = 12
    private const val HOUR_MS = 60 * 60 * 1000L
    private const val GOODBYE_WAIT_MS = 2_400
}
