package com.adamstudio.workspace.data.local

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.adamstudio.workspace.data.model.TrackerEnvironmentHeader
import com.adamstudio.workspace.data.model.TrackerLevel
import com.adamstudio.workspace.data.model.TrackerReport
import com.adamstudio.workspace.data.model.TrackerSnapshot
import com.adamstudio.workspace.service.LiveDeviceControlBridge
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Formats UniversalTracker snapshots into JSON reports and human-readable text summaries.
 * Uses ThreadLocal SimpleDateFormat instances to avoid per-call formatter allocations.
 */
internal object UniversalTrackerExporter {

    private val summaryDateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    }

    fun buildReport(
        snapshot: TrackerSnapshot,
        context: Context?,
        nowMs: Long,
    ): TrackerReport {
        val env = context?.let { buildEnvironmentHeader(it, nowMs) } ?: TrackerEnvironmentHeader(
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            generatedAtMs = nowMs,
        )
        return TrackerReport(
            schemaVersion = 1,
            environment = env,
            summary = snapshot.summary,
            lastCrash = snapshot.lastCrash,
            events = snapshot.events,
        )
    }

    fun exportReportJson(
        prettyJson: Json,
        snapshot: TrackerSnapshot,
        context: Context?,
        nowMs: Long,
    ): String = prettyJson.encodeToString(buildReport(snapshot, context, nowMs))

    fun exportSummaryText(
        snapshot: TrackerSnapshot,
        context: Context?,
        nowMs: Long,
    ): String {
        val report = buildReport(snapshot, context, nowMs)
        val env = report.environment
        val sum = report.summary
        val fmt = summaryDateFormat.get() ?: SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("=== Adam Studio Universal Tracker ===")
        sb.appendLine("Waktu: ${fmt.format(Date(env.generatedAtMs))}")
        sb.appendLine("App: ${env.versionName} (${env.versionCode}) • Android ${env.androidRelease} (API ${env.sdkInt}) • ${env.deviceModel}")
        sb.appendLine("Izin: Accessibility=${env.accessibilityEnabled} • Overlay=${env.overlayPermissionGranted} • Mic=${env.recordAudioGranted} • Notif=${env.postNotificationsGranted}")
        val dropNote = if (sum.droppedEventsCount > 0L) " • DROPPED=${sum.droppedEventsCount}" else ""
        sb.appendLine("Total: ${sum.totalEvents} event | ERROR=${sum.errorCount} • FATAL=${sum.fatalCount} • WARN=${sum.warnCount} • UNKNOWN=${sum.unknownEventCount}$dropNote")
        report.lastCrash?.let { c ->
            sb.appendLine("Crash Terakhir (${fmt.format(Date(c.timestampMs))}): ${c.exceptionClass}: ${c.message}")
            if (c.stackTrace.isNotBlank()) {
                sb.appendLine(c.stackTrace.take(800))
            }
        }
        val topIssues = report.events
            .asReversed()
            .filter {
                it.level == TrackerLevel.FATAL ||
                    it.level == TrackerLevel.ERROR ||
                    it.level == TrackerLevel.WARN ||
                    it.event.contains("unknown", ignoreCase = true) ||
                    it.event.startsWith("unk_")
            }
            .take(15)
        if (topIssues.isNotEmpty()) {
            sb.appendLine("--- Isu Terbaru ---")
            for (ev in topIssues) {
                val reqSuffix = ev.requestId?.takeIf { it.isNotBlank() }?.let { " [req=$it]" }.orEmpty()
                sb.appendLine("[${fmt.format(Date(ev.timestampMs))}] ${ev.level.label} ${ev.feature.label}/${ev.event}$reqSuffix: ${ev.message}")
            }
        }
        return sb.toString().trim()
    }

    private fun buildEnvironmentHeader(context: Context, nowMs: Long): TrackerEnvironmentHeader {
        val pm = context.packageManager
        val pkg = context.packageName
        val pInfo = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
        val versionName = pInfo?.versionName.orEmpty()
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pInfo?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            (pInfo?.versionCode ?: 0).toLong()
        }
        val accessibility = runCatching { LiveDeviceControlBridge.isAccessibilityEnabled(context) }.getOrDefault(false)
        val overlay = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val recordAudio = runCatching {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val postNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        } else {
            true
        }
        return TrackerEnvironmentHeader(
            appName = "Adam Studio",
            packageName = pkg,
            versionName = versionName,
            versionCode = versionCode,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            accessibilityEnabled = accessibility,
            overlayPermissionGranted = overlay,
            recordAudioGranted = recordAudio,
            postNotificationsGranted = postNotif,
            generatedAtMs = nowMs,
        )
    }
}
