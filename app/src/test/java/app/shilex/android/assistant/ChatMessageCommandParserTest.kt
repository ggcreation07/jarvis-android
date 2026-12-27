package app.shilex.android.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMessageCommandParserTest {
    @Test
    fun extractsFencedBlockCommandsOutOfChatProse() {
        val raw = """
            Termux me SSH start karne ke liye ye commands chalao:
            ```sh
            # Update packages first
            $ pkg update && pkg install openssh -y
            passwd
            sshd
            ss -tlnp | grep 8022
            ```
            Iske baad Jarvis se connect ho jayega.
        """.trimIndent()

        val parsed = ChatMessageCommandParser.parse(raw)
        assertEquals(
            "Termux me SSH start karne ke liye ye commands chalao:\nIske baad Jarvis se connect ho jayega.",
            parsed.proseText,
        )
        assertEquals(
            listOf(
                "pkg update && pkg install openssh -y",
                "passwd",
                "sshd",
                "ss -tlnp | grep 8022",
            ),
            parsed.commands,
        )
    }

    @Test
    fun keepsMultiLineShellContinuationAsSingleCopyableCommand() {
        val raw = """
            Ye pipeline chalao:
            ```bash
            subfinder -d example.com -silent | \
            httpx -silent -status-code
            ```
        """.trimIndent()

        val parsed = ChatMessageCommandParser.parse(raw)
        assertEquals("Ye pipeline chalao:", parsed.proseText)
        assertEquals(
            listOf("subfinder -d example.com -silent | \\\nhttpx -silent -status-code"),
            parsed.commands,
        )
    }

    @Test
    fun extractsInlineBacktickedCommandsAndStandaloneCommandLines() {
        val raw = """
            Pehle `subfinder -d target.com -silent` run karo.
            $ httpx -l subs.txt -silent
            nuclei -u https://app.target.com -severity high,critical
            Aur scope check karte rehna.
        """.trimIndent()

        val parsed = ChatMessageCommandParser.parse(raw)
        assertEquals(
            "Pehle run karo.\nAur scope check karte rehna.",
            parsed.proseText,
        )
        assertEquals(
            listOf(
                "subfinder -d target.com -silent",
                "httpx -l subs.txt -silent",
                "nuclei -u https://app.target.com -severity high,critical",
            ),
            parsed.commands,
        )
    }

    @Test
    fun doesNotMistakeNormalConversationAboutCommandsForRunnableCommands() {
        val raw = "pkg install kya hota hai aur ssh kaise kaam karta hai?"
        val parsed = ChatMessageCommandParser.parse(raw)
        assertEquals(raw, parsed.proseText)
        assertEquals(emptyList<String>(), parsed.commands)
    }

    @Test
    fun mergesExplicitCommandsWithExtractedOnesWithoutDuplicates() {
        val parsed = ChatMessageCommandParser.parse(
            rawText = "Ye command copy karke Termux me paste karo.",
            explicitCommands = listOf("$ ssh -p 8022 u0_a123@127.0.0.1", "ssh -p 8022 u0_a123@127.0.0.1"),
        )
        assertEquals("Ye command copy karke Termux me paste karo.", parsed.proseText)
        assertEquals(listOf("ssh -p 8022 u0_a123@127.0.0.1"), parsed.commands)
    }
}
