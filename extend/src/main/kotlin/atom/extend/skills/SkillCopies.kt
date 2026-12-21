package atom.extend.skills

import java.io.File

/** A skill as a linked memory app keeps it: SKILL.md's text and the skill's other files by path. */
data class SkillCopy(val name: String, val skillMd: String, val files: Map<String, ByteArray>)

/**
 * Skills copied out to a linked memory app (Engram) and back. Out: SKILL.md always, other files only while each one
 * and all together stay small, so a skill's copy fits one Link message. Back: a copy from outside is checked like a
 * skill from a zip (a valid SKILL.md whose name matches, safe paths, the same size limits) and goes through the store's
 * staged install, which never replaces a skill already on the phone.
 */
object SkillCopies {
    const val MAX_FILE = 64 * 1024
    const val MAX_TOTAL = 512 * 1024

    /** A copy and the files left out of it for their size. */
    data class Packed(val copy: SkillCopy, val left: List<String>)

    /** The copy of the skill [name] with [files] (path to size) read by [read]; null when it has no readable SKILL.md. */
    fun pack(name: String, files: List<Pair<String, Long>>, read: (String) -> ByteArray?, budget: Int = MAX_TOTAL): Packed? {
        val md = read(SkillManifest.FILE)?.toString(Charsets.UTF_8) ?: return null
        var used = md.toByteArray(Charsets.UTF_8).size
        val out = LinkedHashMap<String, ByteArray>()
        val left = ArrayList<String>()
        for ((path, size) in files.sortedBy { it.first }) {
            if (path == SkillManifest.FILE) continue
            if (size > MAX_FILE || used + size > budget) {
                left += path
                continue
            }
            val bytes = read(path)
            if (bytes == null || bytes.size > MAX_FILE || used + bytes.size > budget) {
                left += path
                continue
            }
            out[path] = bytes
            used += bytes.size
        }
        return Packed(SkillCopy(name, md, out), left)
    }

    /** Checks [copy] and writes it under [staging] for [SkillStore.install]; throws [SkillException] when anything is off. */
    fun stage(copy: SkillCopy, staging: File): StagedSkill {
        if (copy.skillMd.toByteArray(Charsets.UTF_8).size > MAX_FILE) throw SkillException("SKILL.md is too large.")
        val manifest = SkillManifest.parse(copy.skillMd).getOrElse { throw it as? SkillException ?: SkillException("SKILL.md could not be read.") }
        if (manifest.name != copy.name) throw SkillException("SKILL.md names another skill (${manifest.name}).")
        if (copy.files.values.sumOf { it.size.toLong() } + copy.skillMd.length > MAX_TOTAL) throw SkillException("The skill is too large.")
        val dir = File(staging, manifest.name).apply { mkdirs() }
        val base = dir.canonicalFile
        File(dir, SkillManifest.FILE).writeText(copy.skillMd)
        for ((path, bytes) in copy.files) {
            val rel = SkillZip.safeRelativePath(path) ?: throw SkillException("\"$path\" is not a safe file name.")
            if (rel == SkillManifest.FILE) continue
            if (bytes.size > MAX_FILE) throw SkillException("\"$rel\" is too large.")
            val f = File(dir, rel).canonicalFile
            if (!f.path.startsWith(base.path + File.separator)) throw SkillException("\"$path\" is outside the skill.")
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        return StagedSkill(manifest, dir)
    }

    /** Installs every copy that checks out; one that does not is skipped with its reason, the others still install. */
    suspend fun install(store: SkillStore, copies: List<SkillCopy>): InstallReport {
        val staged = ArrayList<StagedSkill>()
        val skipped = ArrayList<String>()
        for (c in copies) {
            val dir = store.newStaging()
            try {
                staged += stage(c, dir)
            } catch (e: SkillException) {
                store.discard(dir)
                skipped += "${c.name} (${e.message})"
            }
        }
        if (staged.isEmpty()) return InstallReport(emptyList(), skipped)
        val report = store.install(staged) { false }
        return InstallReport(report.installed, skipped + report.skipped)
    }
}
