package app.shilex.android.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptTest {
    @Test
    fun joinsPiecesFromTheSameSide() {
        val t = Transcript()
        t.add(fromUser = true, "Mausam ")
        val lines = t.add(fromUser = true, " kaisa hai?")
        assertEquals(1, lines.size)
        assertEquals("Mausam kaisa hai?", lines[0].text)
    }

    @Test
    fun switchesSidesAndEndsTurns() {
        val t = Transcript()
        t.add(fromUser = true, "Hi")
        t.add(fromUser = false, "Hello")
        t.endTurn()
        val lines = t.add(fromUser = false, "Anything else?")
        assertEquals(listOf("Hi", "Hello", "Anything else?"), lines.map { it.text })
        assertEquals(listOf(true, false, false), lines.map { it.fromUser })
    }

    @Test
    fun keepsOnlyTheNewestLines() {
        val t = Transcript(limit = 2)
        t.add(fromUser = true, "a")
        t.add(fromUser = false, "b")
        val lines = t.add(fromUser = true, "c")
        assertEquals(listOf("b", "c"), lines.map { it.text })
    }

    @Test
    fun clearsAllLines() {
        val t = Transcript()
        t.add(fromUser = true, "Hi")
        t.add(fromUser = false, "Hello")
        t.clear()
        assertEquals(emptyList<Line>(), t.snapshot())
    }

    @Test
    fun preservesNewlinesAndAttachesSeparateCommands() {
        val t = Transcript()
        t.add(fromUser = true, "Termux ssh command do")
        t.attachCommands(listOf("$ pkg update && pkg install openssh -y", "sshd", "sshd"))
        val lines = t.add(fromUser = false, "Ye commands Termux me chalao.\nPhir port 8022 check karo.")
        assertEquals(2, lines.size)
        val reply = lines[1]
        assertEquals("Ye commands Termux me chalao.\nPhir port 8022 check karo.", reply.text)
        assertEquals(listOf("pkg update && pkg install openssh -y", "sshd"), reply.commands)
    }

    @Test
    fun attachesCommandsToExistingOpenAssistantLine() {
        val t = Transcript()
        t.add(fromUser = false, "Pehle update karo.\n")
        val lines = t.attachCommands(listOf("pkg update", "ss -tlnp | grep 8022"))
        assertEquals(1, lines.size)
        assertEquals("Pehle update karo.\n", lines[0].text)
        assertEquals(listOf("pkg update", "ss -tlnp | grep 8022"), lines[0].commands)
    }
}
