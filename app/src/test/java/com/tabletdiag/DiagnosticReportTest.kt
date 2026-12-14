package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class DiagnosticReportTest {
 @Test fun structuredReportPreservesSectionsAndEmptyState() {
 val sections=linkedMapOf("Connected USB devices" to "VID 05AC PID 12A8\nManufacturer: Apple\nInterface 0 endpoint 129","Connected Bluetooth GATT devices" to "Name: UART","Authorization" to "USB UI armed: false","System telemetry" to "SDK 34","Serial text" to "","ADB / Fastboot / root output" to "version")
 val report=DiagnosticReport.format(sections)
 sections.forEach{(key,value)->assertTrue(report.contains("=== "+key+" ==="));assertTrue(report.contains(value.ifBlank{"No data recorded"}))}
 assertTrue(report.startsWith("StudioBox 2.3 Beta"))
 }
}
