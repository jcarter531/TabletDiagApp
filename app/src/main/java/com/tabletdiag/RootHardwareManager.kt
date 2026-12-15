package com.tabletdiag

import com.topjohnwu.superuser.Shell
import android.content.Context

class RootHardwareManager(private val context: Context? = null) {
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

    fun detect(): Boolean {
        val j = journal()
        j?.operation("Root detection requested")
        return try { recordAvailability(j, Shell.getShell().isRoot) }
        catch (e: Exception) { recordFailure(j, "detection", e); throw e }
    }

    enum class Diagnostic(val command: String) {
        USB_NODES("ls -lR /dev/bus/usb"),
        STORAGE("ls -l /dev/block; cat /proc/partitions"),
        KERNEL_USB("dmesg | grep -iE 'usb|xhci|ehci|otg' | tail -n 200")
    }

    fun inspect(diagnostic: Diagnostic): String {
        val j = journal()
        j?.operation("Root diagnostic requested: ${diagnostic.name}")
        try {
            val shell = Shell.getShell()
            check(recordAvailability(j, shell.isRoot)) { "Root permission unavailable" }
            val out = ArrayList<String>()
            val err = ArrayList<String>()
            val result = shell.newJob().add(diagnostic.command).to(out, err).exec()
            return recordDiagnostic(j, diagnostic, out, err, result.code)
        } catch (e: Exception) {
            recordFailure(j, diagnostic.name, e)
            throw e
        }
    }
}
