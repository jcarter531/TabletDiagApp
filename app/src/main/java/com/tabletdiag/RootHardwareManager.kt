package com.tabletdiag

import com.topjohnwu.superuser.Shell

class RootHardwareManager {
    fun detect(): Boolean = Shell.getShell().isRoot

    enum class Diagnostic(val command: String) {
        USB_NODES("ls -lR /dev/bus/usb"),
        STORAGE("ls -l /dev/block; cat /proc/partitions"),
        KERNEL_USB("dmesg | grep -iE 'usb|xhci|ehci|otg' | tail -n 200")
    }

    fun inspect(diagnostic: Diagnostic): String {
        val shell = Shell.getShell()
        check(shell.isRoot) { "Root permission unavailable" }
        val out = ArrayList<String>()
        val err = ArrayList<String>()
        val result = shell.newJob().add(diagnostic.command).to(out, err).exec()
        return (out + err + "Exit: ${result.code}").joinToString("\n")
    }
}
