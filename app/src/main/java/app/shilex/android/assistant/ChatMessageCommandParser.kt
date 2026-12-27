package app.shilex.android.assistant

/**
 * Separates normal conversational chat text from runnable shell / Termux commands so the UI
 * renders clean prose in the chat bubble and each command in its own standalone card with a
 * dedicated Copy button (never mixing chat prose into the copied command).
 */
data class ParsedChatMessage(
    val proseText: String,
    val commands: List<String>,
)

object ChatMessageCommandParser {
    private val FENCED_BLOCK_REGEX = Regex("""```(?:[a-zA-Z0-9_+-]+)?[ \t]*\n?([\s\S]*?)```""")
    private val INLINE_BACKTICK_REGEX = Regex("""`([^`\n]{2,320})`""")

    private val KNOWN_BINARIES = setOf(
        "pkg", "apt", "apt-get", "pip", "pip3", "python", "python3", "node", "npm", "npx", "go",
        "git", "curl", "wget", "dig", "nslookup", "host", "whois", "openssl", "jq", "nmap",
        "subfinder", "httpx", "nuclei", "ffuf", "gobuster", "feroxbuster", "dirsearch", "sqlmap",
        "amass", "katana", "dalfox", "nikto", "waybackurls", "gau", "masscan", "rustscan",
        "ssh", "sshd", "scp", "sftp", "passwd", "whoami", "ss", "netstat", "ip", "ifconfig",
        "ping", "traceroute", "nc", "ncat", "socat", "chmod", "chown", "mkdir", "rm", "cp", "mv",
        "cat", "grep", "egrep", "sed", "awk", "head", "tail", "ls", "find", "tar", "unzip",
        "export", "echo", "pkill", "kill", "ps", "top", "termux-reload-settings", "termux-setup-storage",
    )

    fun parse(rawText: String, explicitCommands: List<String> = emptyList()): ParsedChatMessage {
        val extracted = mutableListOf<String>()
        explicitCommands.forEach { cmd ->
            val clean = normalizeCommand(cmd)
            if (clean.isNotEmpty() && clean !in extracted) extracted += clean
        }

        // 1. Extract fenced code blocks (```sh ... ```) out of prose.
        val withoutFences = FENCED_BLOCK_REGEX.replace(rawText) { match ->
            val block = match.groupValues[1].trim()
            if (block.isNotEmpty()) {
                splitBlockIntoCommands(block).forEach { cmd ->
                    if (cmd !in extracted) extracted += cmd
                }
            }
            "\n"
        }

        // 2. Extract inline backticked runnable commands (e.g. `subfinder -d example.com -silent`).
        val withoutInlineCmds = INLINE_BACKTICK_REGEX.replace(withoutFences) { match ->
            val inner = normalizeCommand(match.groupValues[1])
            if (looksLikeShellCommand(inner, strict = false)) {
                if (inner !in extracted) extracted += inner
                ""
            } else {
                match.value
            }
        }

        // 3. Extract standalone command lines not wrapped in backticks.
        val keptProseLines = mutableListOf<String>()
        for (rawLine in withoutInlineCmds.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val candidate = normalizeCommand(trimmed)
            if (trimmed.startsWith("$ ") && candidate.isNotEmpty()) {
                if (candidate !in extracted) extracted += candidate
            } else if (looksLikeShellCommand(candidate, strict = true)) {
                if (candidate !in extracted) extracted += candidate
            } else {
                // Clean up leftover empty bullet or trailing "command:" fragments when inline cmd was removed.
                val cleanedProse = trimmed
                    .replace(Regex("""[ \t]{2,}"""), " ")
                    .trim()
                if (cleanedProse.isNotEmpty() && cleanedProse != "-" && cleanedProse != "•") {
                    keptProseLines += cleanedProse
                }
            }
        }

        val prose = keptProseLines.joinToString("\n").trim()
        return ParsedChatMessage(proseText = prose, commands = extracted)
    }

    internal fun splitBlockIntoCommands(block: String): List<String> {
        val rawLines = block.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (rawLines.isEmpty()) return emptyList()
        if (rawLines.size == 1) {
            return listOfNotNull(normalizeCommand(rawLines.first()).takeIf { it.isNotEmpty() })
        }
        val isMultiLineScript = rawLines.any { line ->
            line.endsWith("\\") ||
                line.endsWith("|") ||
                line.endsWith("&&") ||
                line.endsWith("||") ||
                line.endsWith("{") ||
                line.endsWith("then") ||
                line.endsWith("do") ||
                line.startsWith("if ") ||
                line.startsWith("for ") ||
                line.startsWith("while ")
        }
        return if (isMultiLineScript) {
            listOf(rawLines.joinToString("\n") { normalizeCommand(it) }.trim()).filter { it.isNotEmpty() }
        } else {
            rawLines.map { normalizeCommand(it) }.filter { it.isNotEmpty() }
        }
    }

    internal fun normalizeCommand(raw: String): String =
        raw.trim().removePrefix("$ ").trim()

    internal fun looksLikeShellCommand(candidate: String, strict: Boolean): Boolean {
        val s = candidate.trim()
        if (s.isEmpty() || s.contains('\n')) return false
        val firstToken = s.substringBefore(' ').substringAfterLast('/').lowercase()
        if (firstToken !in KNOWN_BINARIES) return false
        if (!strict) return true
        // In strict (un-backticked bare line) mode, avoid swallowing normal sentences like "pkg install kya hota hai".
        if (s.endsWith("?") || Regex("""\b(kya|kaise|hota|hai|mein|me|karo|batao|the|is|are|will|you|this|that)\b""", RegexOption.IGNORE_CASE).containsMatchIn(s) &&
            !s.contains(" -") && !s.contains("&&") && !s.contains("|") && !s.contains("=")
        ) {
            return false
        }
        val hasArgs = s.contains(' ')
        return hasArgs || firstToken in setOf("sshd", "passwd", "whoami", "termux-reload-settings", "termux-setup-storage")
    }
}
