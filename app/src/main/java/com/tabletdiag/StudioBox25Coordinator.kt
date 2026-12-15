package com.tabletdiag

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

/**
 * Shared attachment scope. Storage identity is never a hardware authorization token.
 * Consumers must still use their existing transport, SecurityPolicy and Confirmation checks.
 * No hardware operation is performed or authorized by this coordinator.
 */
class StudioBox25Coordinator(context: Context) : AutoCloseable {
    enum class Workspace { COMMAND_DISCOVERY, COMMAND_CENTER, W960_THERMOSTAT, MEMORY_EXPLORER, SESSION_HISTORY_EXPORT }
    enum class Capability { OFFLINE_ONLY, USB_PERMISSION_MISSING, USB_CONNECTED_UNVERIFIED }
    enum class Authorization { LOCKED, EXTERNAL_GATE_ARMED }
    data class Scope internal constructor(
        val identity: DeviceIdentity,
        val sessionId: UUID,
        val logger: PersistentLoggingEngine,
        internal val attachment: UUID
    )
    data class State(val capability: Capability, val authorization: Authorization,
                     val scope: Scope?, val workspace: Workspace?, val cleanupPending: Boolean,
                     val loggingHealthy: Boolean)
    private val app = context.applicationContext
    private val root = app.noBackupFilesDir
    private val usb = app.getSystemService(UsbManager::class.java)
    private val workRoot = File(app.cacheDir, "studiobox25-working")
    private val instanceRoot = File(workRoot, UUID.randomUUID().toString())
    private var device: UsbDevice? = null
    private var scope: Scope? = null
    private var workspace: Workspace? = null
    private var closed = false
    private var cleanupPending = false
    val commandDiscovery = CommandDiscoveryEngine()
    val commandCenter = CommandCenterEngine()
    val thermostat = W960ThermostatEngine()
    val history = SessionHistoryEngine(root)
    val exports = SessionExportManager(history)

    private fun present(d: UsbDevice): Boolean = usb?.deviceList?.values?.any {
        WriteGate.identity(it) == WriteGate.identity(d)
    } == true
    private fun permitted(d: UsbDevice): Boolean = present(d) && usb?.hasPermission(d) == true

    @Synchronized fun attach(d: UsbDevice, identity: DeviceIdentity): Scope {
        check(!closed)
        require(identity.vendorId == d.vendorId && identity.productId == d.productId)
        check(permitted(d)) { "USB target absent or permission missing" }
        reset()
        check(!cleanupPending) { "Temporary working file cleanup pending" }
        val session = UUID.randomUUID()
        val logger = PersistentLoggingEngine(root, WriteGate.identity(d), session, identity = identity)
        val next = Scope(identity, session, logger, UUID.randomUUID())
        device = d
        scope = next
        logger.operation("Attachment session opened")
        return next
    }

    @Synchronized fun state(): State {
        val d = device
        val capability = when {
            d == null || !present(d) -> Capability.OFFLINE_ONLY
            !permitted(d) -> Capability.USB_PERMISSION_MISSING
            else -> Capability.USB_CONNECTED_UNVERIFIED
        }
        if (d != null && capability != Capability.USB_CONNECTED_UNVERIFIED) reset()
        val armed = d != null && scope != null &&
            capability == Capability.USB_CONNECTED_UNVERIFIED &&
            WriteGate.allowed(WriteGate.identity(d), permitted(d))
        return State(capability, if (armed) Authorization.EXTERNAL_GATE_ARMED else Authorization.LOCKED,
            scope, workspace, cleanupPending, scope?.logger?.storageFailure == false)
    }

    /** All workspaces receive the same attachment scope, never a new session on navigation. */
    @Synchronized fun enter(next: Workspace): Scope? {
        check(!closed)
        state()
        workspace = next
        scope?.logger?.operation("Workspace entered: ${next.name}")
        return scope
    }

    @Synchronized fun current(expected: Scope): Boolean {
        state()
        return !closed && scope === expected
    }

    /** Fixed event labels only; do not route credentials or raw command payloads here. */
    @Synchronized fun record(expected: Scope, source: Workspace, success: Boolean): Boolean {
        if (!current(expected)) return false
        val label = "Workspace ${source.name} operation " + if (success) "completed" else "failed"
        return if (success) expected.logger.operation(label) else expected.logger.error(label)
    }

    /** Copies only into an instance-owned cache directory; never deletes user source files. */
    @Synchronized fun importWorkingFile(input: InputStream, maxBytes: Long): File {
        check(!closed)
        state()
        check(!cleanupPending)
        require(maxBytes in 1..(512L * 1024 * 1024))
        if (!instanceRoot.isDirectory && !instanceRoot.mkdirs()) throw IOException("Working directory unavailable")
        check(instanceRoot.canonicalFile.parentFile == workRoot.canonicalFile)
        val file = File.createTempFile("import-", ".bin", instanceRoot)
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException("Import stream made no progress")
                    if (n.toLong() > maxBytes - total) throw IOException("Import exceeds limit")
                    output.write(buffer, 0, n)
                    total += n
                }
            }
            return file
        } catch (e: Exception) {
            if (!file.delete()) cleanupPending = true
            throw e
        }
    }

    /** Call from the USB detach receiver; unrelated detach events do not end the session. */
    @Synchronized fun onDetach(detached: UsbDevice) {
        if (device?.let { WriteGate.identity(it) == WriteGate.identity(detached) } == true) reset()
    }

    @Synchronized fun reset() {
        WriteGate.disarm()
        val old = scope
        scope = null
        device = null
        workspace = null
        old?.logger?.operation("Attachment session closed")
        cleanupPending = !cleanWorkingFiles()
    }

    private fun cleanWorkingFiles(): Boolean = try {
        val path = instanceRoot.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            // walk does not follow symbolic links by default.
            Files.walk(path).use { entries ->
                entries.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
        !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) { false } catch (_: SecurityException) { false }

    @Synchronized override fun close() {
        reset()
        closed = true
    }
}
