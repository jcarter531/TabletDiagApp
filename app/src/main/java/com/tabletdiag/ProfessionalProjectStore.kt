package com.tabletdiag

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/** User-created local project metadata only. It contains no session or authorization credentials. */
data class ProfessionalProjectRecord(
    val id: UUID, val name: String, val objective: String?, val createdEpochMs: Long
) {
    init {
        require(name == name.trim() && name.isNotBlank() && name.length <= 80 && name.none { it.isISOControl() })
        require(objective == null || (objective == objective.trim() && objective.isNotBlank() &&
            objective.length <= 512 && objective.none { it.isISOControl() }))
        require(createdEpochMs > 0)
    }

    fun context(): ProfessionalProjectContext =
        ProfessionalProjectContext(name, objective, java.time.Instant.ofEpochMilli(createdEpochMs).toString())
}

class ProfessionalProjectArchive(projects: List<ProfessionalProjectRecord>, val activeId: UUID?) {
    val projects: List<ProfessionalProjectRecord> = Collections.unmodifiableList(ArrayList(projects))
    val activeProject: ProfessionalProjectRecord? get() = projects.firstOrNull { it.id == activeId }

    init {
        require(this.projects.size <= ProfessionalProjectStore.MAX_PROJECTS)
        require(this.projects.map { it.id }.distinct().size == this.projects.size)
        require(activeId == null || this.projects.any { it.id == activeId })
    }
}

/**
 * Bounded, checksummed metadata archive in application-private storage. The checksum detects
 * accidental corruption; it is not authentication. No project action touches device transports.
 */
class ProfessionalProjectStore(private val directory: File) {
    companion object {
        const val MAX_PROJECTS = 128
        private const val MAX_BYTES = 300 * 1024
        private const val MAGIC = 0x53504250
        private const val VERSION = 1
        private val archiveLock = Any()
    }
    private val archive = File(directory, "projects.bin")

    private fun encode(value: ProfessionalProjectArchive): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeBoolean(value.activeId != null)
            value.activeId?.let { out.writeUTF(it.toString()) }
            out.writeInt(value.projects.size)
            value.projects.forEach { project ->
                out.writeUTF(project.id.toString())
                out.writeUTF(project.name)
                out.writeBoolean(project.objective != null)
                project.objective?.let { out.writeUTF(it) }
                out.writeLong(project.createdEpochMs)
            }
        }
        val body = buffer.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(body)
        return (body + digest).also { require(it.size <= MAX_BYTES) }
    }

    private fun decode(bytes: ByteArray): ProfessionalProjectArchive {
        require(bytes.size in 45..MAX_BYTES) { "Invalid project archive size" }
        val body = bytes.copyOfRange(0, bytes.size - 32)
        val digest = bytes.copyOfRange(bytes.size - 32, bytes.size)
        require(MessageDigest.isEqual(digest, MessageDigest.getInstance("SHA-256").digest(body))) {
            "Project archive checksum mismatch"
        }
        DataInputStream(ByteArrayInputStream(body)).use { input ->
            require(input.readInt() == MAGIC && input.readInt() == VERSION) { "Unknown project archive version" }
            val active = if (input.readBoolean()) UUID.fromString(input.readUTF()) else null
            val count = input.readInt()
            require(count in 0..MAX_PROJECTS)
            val projects = List(count) {
                val id = UUID.fromString(input.readUTF())
                val name = input.readUTF()
                val objective = if (input.readBoolean()) input.readUTF() else null
                ProfessionalProjectRecord(id, name, objective, input.readLong())
            }
            require(input.read() == -1) { "Trailing project data" }
            return ProfessionalProjectArchive(projects, active)
        }
    }

    fun load(): ProfessionalProjectArchive = synchronized(archiveLock) {
        check(!Files.isSymbolicLink(directory.toPath()) && !Files.isSymbolicLink(archive.toPath()))
        if (!Files.exists(archive.toPath(), LinkOption.NOFOLLOW_LINKS))
            return@synchronized ProfessionalProjectArchive(emptyList(), null)
        check(Files.isRegularFile(archive.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(archive.length() in 45L..MAX_BYTES.toLong())
        val bytes = archive.inputStream().use { source ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var used = 0
            while (used < buffer.size) {
                val read = source.read(buffer, used, buffer.size - used)
                if (read < 0) break
                used += read
            }
            require(used <= MAX_BYTES)
            buffer.copyOf(used)
        }
        decode(bytes)
    }

    private fun persist(value: ProfessionalProjectArchive): ProfessionalProjectArchive {
        val bytes = encode(value)
        check(!Files.isSymbolicLink(directory.toPath()) && !Files.isSymbolicLink(archive.toPath()))
        check(directory.isDirectory || directory.mkdirs()) { "Project directory unavailable" }
        val temporary = File.createTempFile("project-", ".tmp", directory)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            // Fail closed on filesystems that cannot atomically replace the archive.
            Files.move(temporary.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
        return value
    }

    fun create(name: String, objective: String?, now: Long = System.currentTimeMillis()): ProfessionalProjectArchive = synchronized(archiveLock) {
        val before = load()
        require(before.projects.size < MAX_PROJECTS) { "Project capacity reached" }
        val project = ProfessionalProjectRecord(UUID.randomUUID(), name.trim(),
            objective?.trim()?.takeIf { it.isNotEmpty() }, now)
        persist(ProfessionalProjectArchive(listOf(project) + before.projects, project.id))
    }

    /** Edit only the selected record's local metadata; reject stale dialogs rather than overwrite. */
    fun update(expected: ProfessionalProjectRecord, name: String, objective: String?): ProfessionalProjectArchive =
        synchronized(archiveLock) {
            val before = load()
            val current = before.projects.firstOrNull { it.id == expected.id }
            require(current == expected) { "Project changed or no longer exists" }
            val updated = expected.copy(name = name.trim(),
                objective = objective?.trim()?.takeIf { it.isNotEmpty() })
            if (updated == expected) before
            else persist(ProfessionalProjectArchive(before.projects.map { if (it.id == expected.id) updated else it },
                before.activeId))
        }

    fun select(id: UUID): ProfessionalProjectArchive = synchronized(archiveLock) {
        val before = load()
        require(before.projects.any { it.id == id }) { "Unknown project" }
        persist(ProfessionalProjectArchive(before.projects, id))
    }

    fun closeProject(): ProfessionalProjectArchive = synchronized(archiveLock) {
        val before = load()
        if (before.activeId == null) before else persist(ProfessionalProjectArchive(before.projects, null))
    }
}
