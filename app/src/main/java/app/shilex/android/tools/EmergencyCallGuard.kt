package app.shilex.android.tools

import android.content.Context
import android.os.Build
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import app.shilex.android.local.HindiWords

/**
 * Blocks emergency and sensitive public-service calls (police, ambulance, fire, emergency
 * helplines) so JARVIS can never accidentally place them automatically, while keeping normal
 * contact calls direct and confirmation-free as requested.
 */
object EmergencyCallGuard {
    /** Exact emergency and sensitive helpline numbers (India + international). */
    private val BLOCKED_NUMBERS = setOf(
        // India emergency & sensitive helplines
        "100", "101", "102", "104", "108", "112", "139", "181",
        "1033", "1070", "1073", "1077", "1078",
        "1090", "1091", "1096", "1098",
        "1906", "1930", "1962", "14416", "155260",
        // Major international emergency numbers
        "911", "999", "000", "110", "111", "119", "118", "122", "15", "17", "18",
    )

    /** Sensitive/emergency service names (word-boundary matched to avoid false hits like "Copeland"). */
    private val BLOCKED_NAME_REGEX = Regex(
        """\b(police|policeman|police\s+station|thana|daroga|cops?|""" +
            """ambulance|ambulens|fire\s*brigade|fire\s*department|fire\s*service|fire\s*station|damkal|""" +
            """emergency|emargency|emergency\s+call|emergency\s+number|emergency\s+service|sos|""" +
            """helpline|help\s+line|women\s+helpline|child\s+helpline|cyber\s+crime|""" +
            """disaster\s+management|coast\s+guard|traffic\s+police|""" +
            """100|101|102|104|108|112|181|911|999|1091|1098|1090|1930|155260)\b""",
        RegexOption.IGNORE_CASE,
    )

    const val REFUSAL_MESSAGE =
        "Main emergency ya sensitive calls (jaise police, ambulance, fire brigade ya helpline numbers) nahi laga sakta. " +
            "Agar real emergency hai to kripya apne Phone dialer se khud dial karein."

    /** Pure check on name and/or number (unit-tested without Android). */
    fun isBlockedText(name: String, number: String): Boolean =
        isBlockedNumber(number) || isBlockedName(name)

    /** Checks whether [number] matches a blocked emergency or sensitive helpline code. */
    fun isBlockedNumber(raw: String): Boolean {
        val digits = raw.filter(Char::isDigit)
        if (digits.isEmpty()) return false
        if (digits in BLOCKED_NUMBERS) return true
        // Handle leading trunk zero (e.g. 0100, 0112) or +91 / 0091 prefix on short emergency codes only.
        val stripped = when {
            digits.startsWith("0091") && digits.length in 6..10 -> digits.removePrefix("0091")
            digits.startsWith("91") && digits.length in 4..8 -> digits.removePrefix("91")
            digits.startsWith("0") && digits.length in 4..7 -> digits.removePrefix("0")
            else -> digits
        }
        return stripped in BLOCKED_NUMBERS
    }

    /** Checks whether [name] refers to police, ambulance, fire, emergency, or helpline services. */
    fun isBlockedName(raw: String): Boolean {
        val clean = HindiWords.latin(raw)
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isEmpty()) return false
        return BLOCKED_NAME_REGEX.containsMatchIn(clean)
    }

    /** Full runtime check combining our deterministic list with Android's carrier emergency DB. */
    fun isBlocked(context: Context, name: String, number: String): Boolean {
        if (isBlockedText(name, number)) return true
        if (number.isNotBlank() && isPlatformEmergencyNumber(context, number)) return true
        return false
    }

    private fun isPlatformEmergencyNumber(context: Context, number: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
        } else {
            @Suppress("DEPRECATION")
            PhoneNumberUtils.isEmergencyNumber(number)
        }
    }.getOrDefault(false)
}
