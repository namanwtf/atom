package atom.linux

import atom.linux.term.SessionEntry
import atom.linux.term.SessionMode
import atom.linux.term.SessionOwner
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxToolsTest {
    private companion object {
        val LENIENT = Json { ignoreUnknownKeys = true }
    }

    @Test
    fun envNamesMapToShells() {
        assertEquals(ShellEnv.Linux, LinuxTools.parseEnv(null))
        assertEquals(ShellEnv.Linux, LinuxTools.parseEnv("Linux"))
        assertEquals(ShellEnv.Android, LinuxTools.parseEnv("app"))
        assertEquals(ShellEnv.Root, LinuxTools.parseEnv("su"))
        assertNull(LinuxTools.parseEnv("windows"))
    }

    @Test
    fun aCommandRunsInAndroidsShellWhileLinuxIsNotInstalled() {
        val none = LinuxTools.runEnv(null, LinuxState.NotInstalled)
        assertEquals(RunEnv(ShellEnv.Android, fellBack = true), none)
        assertEquals(RunEnv(ShellEnv.Android, fellBack = true), LinuxTools.runEnv("linux", LinuxState.Failed("no space")))
        assertEquals(
            RunEnv(ShellEnv.Android, fellBack = true),
            LinuxTools.runEnv(null, LinuxState.Installing(Distro.Alpine, "Downloading", 0.3f)),
        )
        // Asking for Android or root is kept as asked, and an unknown env is still refused.
        assertEquals(RunEnv(ShellEnv.Android, fellBack = false), LinuxTools.runEnv("android", LinuxState.NotInstalled))
        assertEquals(RunEnv(ShellEnv.Root, fellBack = false), LinuxTools.runEnv("root", LinuxState.NotInstalled))
        assertNull(LinuxTools.runEnv("windows", LinuxState.NotInstalled))
    }

    @Test
    fun anInstalledDistroStillRunsTheCommand() {
        val ready = LinuxState.Ready(Distro.Alpine, sizeBytes = 12_000_000L, mode = RunMode.Proot)
        assertEquals(RunEnv(ShellEnv.Linux, fellBack = false), LinuxTools.runEnv(null, ready))
        assertEquals(RunEnv(ShellEnv.Linux, fellBack = false), LinuxTools.runEnv("linux", ready))
        assertTrue("Install" in LinuxTools.FELL_BACK_NOTE)
    }

    @Test
    fun aBrokenCommandIsNotBlamedOnLinux() {
        // A missing bracket fails in Android's shell for its own sake: the note must not send the user to install Linux.
        val broken = LinuxTools.fellBackNote(2, "/system/bin/sh: syntax error: unexpected end of file")
        assertTrue("Do not tell the user to install Linux" in broken, broken)
        // A command Android does not have is the case where Linux helps, and a command that worked keeps the usual note.
        assertEquals(LinuxTools.FELL_BACK_NOTE, LinuxTools.fellBackNote(127, "/system/bin/sh: python3: inaccessible or not found"))
        assertEquals(LinuxTools.FELL_BACK_NOTE, LinuxTools.fellBackNote(0, ""))
    }

    @Test
    fun capKeepsHeadAndTail() {
        val s = "A".repeat(500) + "MIDDLE" + "Z".repeat(500)
        val out = LinuxTools.cap(s, 200)
        assertTrue(out.startsWith("A".repeat(80)))
        assertTrue(out.endsWith("Z".repeat(120)))
        assertTrue("chars cut" in out)
        assertTrue("MIDDLE" !in out)
        assertEquals("short", LinuxTools.cap("short", 200))
    }

    @Test
    fun capKeepsErrorLinesFromTheMiddleWhenThereIsRoom() {
        val s = (1..400).joinToString("\n") { "compiling unit $it" } + "\nsrc/main.c:12: error: expected ';'\n" +
            (1..400).joinToString("\n") { "linking part $it" }
        val out = LinuxTools.cap(s, 4_000)
        assertTrue("src/main.c:12: error: expected ';'" in out, out)
        assertTrue(out.startsWith("compiling unit 1\n"))
        assertTrue(out.endsWith("linking part 400"))
        assertTrue(out.length <= 4_200)
    }

    @Test
    fun theAgentUsesOnlyItsOwnSessions() {
        val agents = SessionEntry("s1", SessionMode.Simple, ShellEnv.Linux, SessionOwner.Agent, 1)
        assertNull(LinuxTools.agentSessionProblem("s1", agents))
        // The user's terminals, console or simple, are not the agent's to send to, read or close.
        for (mode in SessionMode.entries) {
            val users = SessionEntry("s2", mode, ShellEnv.Linux, SessionOwner.User, 1)
            val problem = LinuxTools.agentSessionProblem("s2", users)
            assertTrue(problem != null && "belongs to the user" in problem, problem)
        }
    }

    @Test
    fun blockTextShowsCommandAndState() {
        assertEquals("$ ls\n(no output yet)", LinuxTools.blockText("ls", null))
    }

    @Test
    fun terminalTextSizeIsCompactAndBounded() {
        assertEquals(TerminalText.DEFAULT_SP, LinuxConfig().terminalFontSp)
        assertTrue(TerminalText.DEFAULT_SP <= 13f)
        assertEquals(TerminalText.MIN_SP, TerminalText.clamp(1f))
        assertEquals(TerminalText.MAX_SP, TerminalText.clamp(100f))
        assertEquals(TerminalText.DEFAULT_SP, TerminalText.clamp(Float.NaN))
        // Older config files without the field still load, with the default size.
        val old = LENIENT.decodeFromString(LinuxConfig.serializer(), """{"jobCapMinutes":0}""")
        assertEquals(0, old.jobCapMinutes)
        assertEquals(TerminalText.DEFAULT_SP, old.terminalFontSp)
    }
}
