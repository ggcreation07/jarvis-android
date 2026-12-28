package app.shilex.android.tools

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.shilex.android.Diag
import app.shilex.android.control.LockedUse
import app.shilex.android.data.Settings
import app.shilex.android.notify.Replies
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import org.json.JSONObject
import java.util.Locale

/**
 * Calls and messages. Each one opens the right app with everything filled in and the
 * user taps Call or Send there, so the model never completes these on its own.
 */
object CommsTools {
    fun all(): List<PhoneTool> = listOf(CallContact, WhatsAppSend, SmsSend)

    private val who = arrayOf(
        Schema.string("name", "Contact name as the user said it. Leave empty if they gave a number."),
        Schema.string("number", "Phone number, only if the user said one."),
        Schema.string("which", "Which of the contact's numbers, e.g. mobile, work, or the last digits."),
    )

    private object CallContact : PhoneTool {
        override val name = "call_contact"

        override fun declaration() = Schema.function(
            name,
            "Places a phone call directly to a normal contact or number (never emergency or sensitive services like police, ambulance, fire, or helplines). " +
                "Place the call right away when the user already asked; only ask first if unclear.",
            *who,
            Schema.boolean("confirmed", "True when the user clearly requested or confirmed the call."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val rawName = args.text("name")
            val rawNumber = args.text("number")
            if (EmergencyCallGuard.isBlocked(host.context, rawName, rawNumber)) {
                Diag.w("tool: blocked emergency/sensitive call request")
                return Results.failed("blocked_sensitive_call", EmergencyCallGuard.REFUSAL_MESSAGE)
            }
            val to = when (val r = Recipients.resolve(args, host, "call")) {
                is Recipients.Result.Found -> r
                is Recipients.Result.Answer -> return r.json
            }
            if (EmergencyCallGuard.isBlocked(host.context, to.name, to.number)) {
                Diag.w("tool: blocked emergency/sensitive resolved call")
                return Results.failed("blocked_sensitive_call", EmergencyCallGuard.REFUSAL_MESSAGE)
            }
            if (LockedUse.locked(host.context)) return lockedCall(to, args.optBoolean("confirmed"), host)
            val userAsked = app.shilex.android.control.SendIntent.userAskedToCall(host.recentUserSpeech())
            val now = android.os.SystemClock.elapsedRealtime()
            val asked = askedToCall?.let { (number, at) -> number == to.number && now - at < CONFIRM_MS } == true
            if (!userAsked && (!args.optBoolean("confirmed") || !asked)) {
                askedToCall = to.number to now
                Diag.i("tool: call_contact awaiting confirmation for ${to.name}")
                return Results.failed(
                    "confirm_first",
                    "Ask \"Call ${to.name}?\" and wait. Call call_contact again with confirmed=true only if the user clearly says yes.",
                )
            }
            if (!host.hasPermission(Manifest.permission.CALL_PHONE)) {
                host.requestPermission(Manifest.permission.CALL_PHONE)
                return Results.needsPermission("Phone")
            }
            askedToCall = null
            Diag.i("tool: call_contact confirmed -> dialing")
            val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", to.number, null))
            return host.openApp(intent, "Phone", "Calling ${to.name} now.")
        }
    }

    @Volatile private var askedToCall: Pair<String, Long>? = null
    @Volatile private var askedToWhatsApp: Pair<String, Long>? = null
    @Volatile private var askedToSms: Pair<String, Long>? = null
    private const val CONFIRM_MS = 60_000L

    /**
     * A locked phone can't show the dialer, and the user may not be able to unlock it: the call
     * starts directly, but only after a spoken yes to "Call <name>?" (the wake phrase proves
     * nothing about who is asking, so the confirmation is always asked, never assumed).
     */
    private fun lockedCall(to: Recipients.Result.Found, confirmed: Boolean, host: ToolHost): JSONObject {
        if (EmergencyCallGuard.isBlocked(host.context, to.name, to.number)) {
            Diag.w("tool: blocked emergency/sensitive lock-screen call")
            return Results.failed("blocked_sensitive_call", EmergencyCallGuard.REFUSAL_MESSAGE)
        }
        if (!Settings(host.context).lockScreenUse) return Results.failed("locked", LockedUse.TOOL_REFUSAL)
        val now = android.os.SystemClock.elapsedRealtime()
        // The phone, not the model, makes sure "Call <name>?" was asked for this number just before.
        val asked = askedToCall?.let { (number, at) -> number == to.number && now - at < CONFIRM_MS } == true
        if (!confirmed || !asked) {
            askedToCall = to.number to now
            return Results.failed(
                "confirm_first",
                "Ask exactly \"Call ${to.name}?\" and wait. Call call_contact again with confirmed=true only if the user clearly says yes.",
            )
        }
        if (!host.hasPermission(Manifest.permission.CALL_PHONE)) {
            return Results.failed("needs_permission", "Calls from the lock screen aren't allowed yet. Say a caregiver can allow them in Settings → Lock screen.")
        }
        askedToCall = null
        val started = runCatching {
            host.context.startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", to.number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        Diag.i("tool: call from the lock screen ${if (started) "started" else "failed"}")
        return if (started) Results.done("Calling ${to.name}.") else Results.failed("error", "The call didn't start. Say so plainly.")
    }

    private object WhatsAppSend : PhoneTool {
        override val name = "whatsapp_send"

        override fun declaration() = Schema.function(
            name,
            "Opens WhatsApp or WhatsApp Business with the message typed in and sends it automatically when Accessibility permission is on. " +
                "Execute directly when the user already asked to send this message.",
            *who,
            Schema.string("message", "The message, in the user's words and language.", required = true),
            Schema.string("app", "Which app to use if both are installed: \"whatsapp\" or \"business\" (WhatsApp Business).", choices = listOf("whatsapp", "business")),
            Schema.boolean("confirmed", "True when the user clearly requested or confirmed sending this message."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val message = args.text("message")
            if (message.isEmpty()) return Results.failed("no_message", "Ask what the message should say.")
            handsFree(args, WHATSAPP)?.let { return it }
            val installed = installedWhatsApps(host.context)
            if (installed.isEmpty()) {
                return Results.failed("not_installed", "Neither WhatsApp nor WhatsApp Business is installed.")
            }
            val requestedApp = args.text("app").lowercase()
            val targetPackage = when {
                "business" in requestedApp || "w4b" in requestedApp -> {
                    if (WHATSAPP_BUSINESS !in installed) {
                        return Results.failed("not_installed", "WhatsApp Business is not installed.")
                    }
                    WHATSAPP_BUSINESS
                }
                "whatsapp" in requestedApp || "normal" in requestedApp || "regular" in requestedApp || "personal" in requestedApp -> {
                    if (WHATSAPP_REGULAR !in installed) {
                        return Results.failed("not_installed", "Regular WhatsApp is not installed.")
                    }
                    WHATSAPP_REGULAR
                }
                installed.size > 1 -> {
                    return Results.ask(
                        "Both WhatsApp and WhatsApp Business are installed. Ask which one to use.",
                        listOf("WhatsApp", "WhatsApp Business"),
                    )
                }
                else -> installed.single()
            }
            val appLabel = if (targetPackage == WHATSAPP_BUSINESS) "WhatsApp Business" else "WhatsApp"
            val to = when (val r = Recipients.resolve(args, host, "message")) {
                is Recipients.Result.Found -> r
                is Recipients.Result.Answer -> return r.json
            }
            val digits = internationalDigits(host.context, to.number)
                ?: return Results.failed("bad_number", "That number doesn't look complete. Ask for it with the country code.")
            val userAsked = app.shilex.android.control.SendIntent.userAskedToSend(host.recentUserSpeech())
            val confirmKey = "$targetPackage|$digits|${message.take(60)}"
            val now = android.os.SystemClock.elapsedRealtime()
            val asked = askedToWhatsApp?.let { (key, at) -> key == confirmKey && now - at < CONFIRM_MS } == true
            if (!userAsked && (!args.optBoolean("confirmed") || !asked)) {
                askedToWhatsApp = confirmKey to now
                Diag.i("tool: whatsapp_send awaiting confirmation for ${to.name}")
                return Results.failed(
                    "confirm_first",
                    "Ask \"Send \\\"$message\\\" to ${to.name} on $appLabel?\" and wait. Call whatsapp_send again with confirmed=true only if the user clearly says yes.",
                )
            }
            askedToWhatsApp = null
            Diag.i("tool: whatsapp_send confirmed -> launching $targetPackage")
            val link = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(message)}")
            val intent = Intent(Intent.ACTION_VIEW, link).setPackage(targetPackage)
            val autoActive = app.shilex.android.control.ControlService.instance?.let { !it.overlay.stopped } == true
            val resultText = if (autoActive) {
                "Opening $appLabel to send the message to ${to.name} automatically."
            } else {
                "$appLabel will open with the message to ${to.name} after you speak; the user taps Send (or turn on Accessibility permission for auto-send)."
            }
            return host.openApp(
                intent,
                appLabel,
                resultText,
            ) { SendCheck.watchWhatsApp(message, targetPackage) }
        }
    }

    private fun installedWhatsApps(context: Context): List<String> {
        val pm = context.packageManager
        return listOf(WHATSAPP_REGULAR, WHATSAPP_BUSINESS).filter { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess || pm.getLaunchIntentForPackage(pkg) != null
        }
    }

    private object SmsSend : PhoneTool {
        override val name = "sms_send"

        override fun declaration() = Schema.function(
            name,
            "Opens the Messages app with an SMS typed in; the user taps Send. Execute directly when the user already asked to send this SMS.",
            *who,
            Schema.string("message", "The message, in the user's words and language.", required = true),
            Schema.boolean("confirmed", "True when the user clearly requested or confirmed sending this SMS."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val message = args.text("message")
            if (message.isEmpty()) return Results.failed("no_message", "Ask what the message should say.")
            handsFree(args, SMS_APPS)?.let { return it }
            val to = when (val r = Recipients.resolve(args, host, "message")) {
                is Recipients.Result.Found -> r
                is Recipients.Result.Answer -> return r.json
            }
            val userAsked = app.shilex.android.control.SendIntent.userAskedToSend(host.recentUserSpeech())
            val confirmKey = "${to.number}|${message.take(60)}"
            val now = android.os.SystemClock.elapsedRealtime()
            val asked = askedToSms?.let { (key, at) -> key == confirmKey && now - at < CONFIRM_MS } == true
            if (!userAsked && (!args.optBoolean("confirmed") || !asked)) {
                askedToSms = confirmKey to now
                Diag.i("tool: sms_send awaiting confirmation for ${to.name}")
                return Results.failed(
                    "confirm_first",
                    "Ask \"Send SMS \\\"$message\\\" to ${to.name}?\" and wait. Call sms_send again with confirmed=true only if the user clearly says yes.",
                )
            }
            askedToSms = null
            Diag.i("tool: sms_send confirmed -> opening Messages")
            val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", to.number, null))
                .putExtra("sms_body", message)
            return host.openApp(intent, "Messages", "Messages will open with the SMS to ${to.name} after you speak; the user taps Send.")
        }
    }

    /** E.164 digits without "+", using the SIM's country for local numbers. */
    private fun internationalDigits(context: Context, number: String): String? {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val region = (telephony?.simCountryIso?.takeIf { it.isNotEmpty() } ?: Locale.getDefault().country)
            .uppercase()
        val e164 = PhoneNumberUtils.formatNumberToE164(number, region)
            ?: number.takeIf { it.trim().startsWith("+") }
        return e164?.filter(Char::isDigit)?.takeIf { it.length >= 8 }
    }
}

/** Turns "Rahul" / "Rahul's work number" / a spoken number into one number, or a question. */
/**
 * If [args]' person just messaged in one of [packages] and the notification has a Reply box,
 * the answer goes through it hands-free (Replies) instead of opening the app.
 */
private fun handsFree(args: JSONObject, packages: Set<String>): JSONObject? {
    val name = args.text("name")
    val id = Replies.idFor(name, packages, System.currentTimeMillis()) ?: return null
    return Results.failed(
        "use_reply",
        "$name just messaged and can be answered without opening the app: call reply_prepare with reply_id $id " +
            "and this message, read its line back and wait for the user's yes.",
    )
}

private const val WHATSAPP_REGULAR = "com.whatsapp"
private const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
private val WHATSAPP = setOf(WHATSAPP_REGULAR, WHATSAPP_BUSINESS)
private val SMS_APPS = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging")

object Recipients {
    sealed interface Result {
        data class Found(val name: String, val number: String) : Result
        data class Answer(val json: JSONObject) : Result
    }

    fun resolve(args: JSONObject, host: ToolHost, verb: String): Result {
        val spoken = args.text("number")
        if (spoken.count(Char::isDigit) >= 6) return Result.Found(args.text("name").ifEmpty { spoken }, spoken)
        val name = args.text("name")
        if (name.isEmpty()) return Result.Answer(Results.failed("no_recipient", "Ask who to $verb."))
        if (!host.hasPermission(ContactsReader.PERMISSION)) {
            host.requestPermission(ContactsReader.PERMISSION)
            return Result.Answer(Results.needsPermission("Contacts"))
        }
        val matches = ContactsReader(host.context).search(name)
        return when {
            matches.isEmpty() -> Result.Answer(
                Results.failed("not_found", "No contact called $name. Ask the user to spell it or say the number."),
            )
            matches.size > 1 -> Result.Answer(
                Results.ask("Several contacts match \"$name\". Ask which one.", matches.take(6).map { it.name }),
            )
            else -> pick(matches.single(), args.text("which"))
        }
    }

    /** One contact: its only number, the one [which] names, or a question. */
    fun pick(contact: Contact, which: String): Result {
        val numbers = contact.numbers
        if (numbers.isEmpty()) return Result.Answer(Results.failed("no_number", "${contact.name} has no phone number saved."))
        if (numbers.size == 1) return Result.Found(contact.name, numbers.single().number)
        val w = which.lowercase().trim()
        val chosen = if (w.isEmpty()) {
            emptyList()
        } else {
            numbers.filter { w in it.label || (w.any(Char::isDigit) && it.number.filter(Char::isDigit).endsWith(w.filter(Char::isDigit))) }
        }
        if (chosen.size == 1) return Result.Found(contact.name, chosen.single().number)
        return Result.Answer(
            Results.ask(
                "${contact.name} has several numbers. Ask which one.",
                numbers.map { "${it.label} ending ${it.number.filter(Char::isDigit).takeLast(4)}" },
            ),
        )
    }
}
