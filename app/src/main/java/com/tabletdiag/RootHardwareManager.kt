package com.tabletdiag

import com.topjohnwu.superuser.Shell
import android.content.Context

class RootHardwareManager(private val context: Context? = null,
    private val coordinator: StudioBox25Coordinator? = null) {
    private var binding: StudioBox25Coordinator.LiveBinding? = null
    private val hostIdentity = DeviceIdentity.usb(0,0,"Tablet_Host_Root",null,false,java.util.UUID.randomUUID())

    /** Never claim root from storage identity or a cached diagnostic result. */
    private fun rootAvailable(): Boolean = Shell.getShell().isRoot

    private fun scopedJournal(): PersistentLoggingEngine? {
        val owner=coordinator ?: return journal()
        val existing=binding
        if(existing!=null && owner.currentBinding(existing)) return owner.rootJournal(existing)
        check(rootAvailable()) { "Root permission unavailable" }
        val next=owner.attachRoot(hostIdentity,::rootAvailable)
        binding=next
        return owner.rootJournal(next)
    }

    private fun requireCurrent() {
        val owner=coordinator ?: return
        check(owner.currentBinding(checkNotNull(binding))) { "Root session unavailable" }
    }

    private fun recordCompletion(success:Boolean) {
        val owner=coordinator ?: return
        binding?.let { owner.recordTransport(it,success) }
    }

    @Synchronized fun releaseSession() {
        val old=binding
        binding=null
        if(old!=null) coordinator?.revokeTransport(old)
    }
    private fun journal() = context?.let { PersistentLoggingEngine(it.noBackupFilesDir, "tablet-host-root") }

    companion object {
        internal fun recordAvailability(journal: PersistentLoggingEngine?, rooted: Boolean): Boolean {
            journal?.operation("Root available=$rooted")
            return rooted
        }
        internal fun recordDiagnostic(journal: PersistentLoggingEngine?, diagnostic: Diagnostic, out: List<String>, err: List<String>, code: Int): String {
            journal?.operation("Root diagnostic ${diagnostic.name} exit=$code decoded libsu text")
            for (line in out) {
                journal?.operation("Root stdout decoded text chars=${line.length}")
                journal?.operation(line, PersistentLoggingEngine.Sensitivity.SECRET)
            }
            for (line in err) {
                journal?.error("Root stderr decoded text chars=${line.length}")
                journal?.error(line, PersistentLoggingEngine.Sensitivity.SECRET)
            }
            if (code != 0) journal?.error("Root diagnostic ${diagnostic.name} nonzero exit=$code")
            return (out + err + "Exit: $code").joinToString("\n")
        }
        internal fun recordFailure(journal: PersistentLoggingEngine?, operation: String, error: Exception) {
            journal?.error("Root $operation failed: "+error.javaClass.simpleName)
        }
    }

    @Synchronized fun detect(): Boolean {
        // Availability probes must not switch away from an existing USB/BLE session.
        val j = journal()
        j?.operation("Root detection requested")
        return try {
            val rooted=recordAvailability(j,rootAvailable())
            if(!rooted) releaseSession()
            rooted
        } catch (e: Exception) {
            releaseSession()
            recordFailure(j, "detection", e)
            throw e
        }
    }

    enum class Diagnostic(val command: String) {
        USB_NODES("ls -lR /dev/bus/usb"),
        STORAGE("ls -l /dev/block; cat /proc/partitions"),
        KERNEL_USB("dmesg | grep -iE 'usb|xhci|ehci|otg' | tail -n 200")
    }

    @Synchronized fun inspect(diagnostic: Diagnostic): String {
        var j:PersistentLoggingEngine? = null
        try {
            val shell = Shell.getShell()
            if(!shell.isRoot) {
                releaseSession()
                j=journal()
                recordAvailability(j,false)
                error("Root permission unavailable")
            }
            j=scopedJournal()
            j?.operation("Root diagnostic requested: ${diagnostic.name}")
            check(recordAvailability(j, shell.isRoot)) { "Root permission unavailable" }
            requireCurrent()
            val out = ArrayList<String>()
            val err = ArrayList<String>()
            val result = shell.newJob().add(diagnostic.command).to(out, err).exec()
            val decoded=recordDiagnostic(j, diagnostic, out, err, result.code)
            check(shell.isRoot) { "Root permission unavailable" }
            requireCurrent()
            recordCompletion(result.code==0)
            return decoded
        } catch (e: Exception) {
            recordFailure(j, diagnostic.name, e)
            recordCompletion(false)
            if(!runCatching { rootAvailable() }.getOrDefault(false)) releaseSession()
            throw e
        }
    }
}
