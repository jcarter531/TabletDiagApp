package com.tabletdiag

/** One in-memory checkpoint per Settings host. Never passed to hardware rollback. */
internal class GuidanceSnapshot(private val version: String) {
    private val session = java.util.UUID.randomUUID().toString()
    private val engine = ConfigurationRollbackEngine(1)
    private val target = "local-professional-ui"
    init { require(version.isNotBlank() && version.none { it.isISOControl() }) }

    fun capture(enabled: Boolean, now: Long): ConfigurationSnapshotRecord =
        ConfigurationSnapshotRecord.create(java.util.UUID.randomUUID().toString(),
            SnapshotScope.WORKSPACE_PREFERENCES, target, version, session, 0L, now,
            mapOf("guided-mode" to enabled.toString()), listOf("Guidance only. No device state."))

    fun read(record: ConfigurationSnapshotRecord): Boolean? {
        if (record.scope != SnapshotScope.WORKSPACE_PREFERENCES ||
            record.targetIdentity != target || record.firmwareVersion != version ||
            record.sessionId != session || record.generation != 0L ||
            record.entries.keys != setOf("guided-mode") || !engine.verifySnapshotIntegrity(record)) return null
        return when (record.entries["guided-mode"]) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    fun changed(record: ConfigurationSnapshotRecord, current: Boolean): Boolean? {
        if (read(record) == null) return null
        val live = capture(current, System.currentTimeMillis())
        return "guided-mode" in engine.computeSnapshotDiff(record, live).changedKeys
    }

    fun restoreValue(record: ConfigurationSnapshotRecord, current: Boolean?, saving: Boolean): Boolean? {
        if (saving || current == null) return null
        return read(record)?.takeIf { it != current }
    }
}
