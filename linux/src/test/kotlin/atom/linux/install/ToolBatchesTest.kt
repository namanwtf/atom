package atom.linux.install

import atom.linux.Distro
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The base tools install in groups, so a timeout or a kill keeps the groups already done (#62). */
class ToolBatchesTest {
    private fun installed(script: String): List<String> =
        script.lines().filter { it.startsWith("apk add") || it.startsWith("apt-get install") }
            .flatMap { it.split(" ").filter { w -> w.isNotBlank() && !w.startsWith("-") && w !in setOf("apk", "add", "apt-get", "install") } }

    @Test
    fun theGroupsInstallExactlyTheFullSet() {
        for (distro in Distro.entries) {
            val grouped = InstallScripts.TOOL_BATCHES.flatMap { installed(InstallScripts.toolsBatch(distro, it, refresh = false, resume = false)) }
            assertEquals(installed(InstallScripts.tools(distro)).sorted(), grouped.sorted(), "$distro")
            assertEquals(grouped.size, grouped.toSet().size, "no package in two groups ($distro)")
        }
        val alpine = InstallScripts.TOOL_BATCHES.flatMap { it.alpine }.toSet()
        listOf("ca-certificates", "bash", "ripgrep", "fd", "git", "openssh-client-default", "curl", "jq", "sqlite", "file", "xz", "unzip", "less", "nano", "htop", "procps", "tar")
            .forEach { assertTrue(it in alpine, it) }
    }

    @Test
    fun onlyTheFirstGroupOfAnAttemptRefreshesAndRepairs() {
        val core = InstallScripts.TOOL_BATCHES.first()
        val first = InstallScripts.toolsBatch(Distro.Alpine, core, refresh = true, resume = true)
        assertTrue("apk fix --no-progress || true" in first && "apk update" in first)
        assertTrue(first.indexOf("apk fix") < first.indexOf("apk update") && first.indexOf("apk update") < first.indexOf("apk add"))
        val later = InstallScripts.toolsBatch(Distro.Alpine, core, refresh = false, resume = false)
        assertFalse("apk fix" in later || "apk update" in later)
        val debian = InstallScripts.toolsBatch(Distro.Debian, core, refresh = true, resume = true)
        assertTrue("dpkg --configure -a || true" in debian && "apt-get update" in debian)
        assertTrue(debian.startsWith("set -e"))
    }

    @Test
    fun debianLinksFdOnlyWithItsGroup() {
        val search = InstallScripts.TOOL_BATCHES.first { it.key == "search" }
        assertTrue("ln -sf /usr/bin/fdfind /usr/local/bin/fd" in InstallScripts.toolsBatch(Distro.Debian, search, refresh = false, resume = false))
        val git = InstallScripts.TOOL_BATCHES.first { it.key == "git" }
        assertFalse("fdfind" in InstallScripts.toolsBatch(Distro.Debian, git, refresh = false, resume = false))
    }

    @Test
    fun aRetrySkipsTheGroupsAlreadyDone() {
        val keys = InstallScripts.TOOL_BATCHES.map { it.key }
        assertEquals(keys, ToolPlan.of(keys, emptySet()).todo)
        assertEquals(listOf("search", "git", "extras"), ToolPlan.of(keys, setOf("core", "net")).todo)
        assertEquals(emptyList(), ToolPlan.of(keys, keys.toSet()).todo)
    }

    @Test
    fun usersGetTheFullSetAndOnlyTheE2eSetupAsksForExtras() {
        assertEquals(InstallScripts.TOOL_BATCHES, InstallScripts.batchesFor(null))
        assertFalse(InstallScripts.TOOL_BATCHES.any { it.key == "python3" })
        assertEquals(listOf("core", "python3"), InstallScripts.batchesFor(setOf("python3", "core")).map { it.key })
    }
}
