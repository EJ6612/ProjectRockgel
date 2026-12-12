// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.data.diagnostics

import android.content.Context
import android.os.Build
import dev.ej6612.projectrockgel.R
import java.util.Locale

/** Where diagnostics emails are sent (SRS R14.7). */
const val DIAGNOSTICS_EMAIL_ADDRESS = "ej6612.dev@outlook.com"

/**
 * One line of technical information for the diagnostics email,
 * e.g. label "Android version", value "17 (API 37)".
 *
 * @property key stable ID used to remember whether the user included it.
 */
data class DiagnosticItem(
    val key: String,
    val label: String,
    val value: String
)

/**
 * Gathers basic app and phone information for troubleshooting.
 *
 * PRIVACY: this only reads general technical details. It never includes the
 * couple's names, wedding dates, vendors, events, or checklists. Nothing here
 * is sent anywhere: the user reviews it and sends it from their own email app.
 */
object DeviceDiagnostics {

    fun collect(context: Context): List<DiagnosticItem> {
        val appName = context.getString(R.string.app_name)

        // versionName and versionCode come from app/build.gradle.kts.
        val appVersion = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.longVersionCode})"
        }.getOrDefault("Unknown")

        val metrics = context.resources.displayMetrics

        return listOf(
            DiagnosticItem(
                key = "app_version",
                label = "App version",
                value = "$appName $appVersion"
            ),
            DiagnosticItem(
                key = "android_version",
                label = "Android version",
                value = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            ),
            DiagnosticItem(
                key = "device",
                label = "Device",
                value = "${Build.MANUFACTURER} ${Build.MODEL}"
            ),
            DiagnosticItem(
                key = "screen",
                label = "Screen",
                value = "${metrics.widthPixels} × ${metrics.heightPixels} px, ${metrics.densityDpi} dpi"
            ),
            DiagnosticItem(
                key = "language",
                label = "Language",
                value = Locale.getDefault().displayName
            )
        )
    }

    /**
     * Builds the email body from the user's description and the items they
     * chose to include.
     */
    fun buildEmailBody(
        problemDescription: String,
        includedItems: List<DiagnosticItem>
    ): String = buildString {
        appendLine("Describe the problem:")
        appendLine(problemDescription.trim().ifEmpty { "(not provided)" })

        if (includedItems.isNotEmpty()) {
            appendLine()
            appendLine("---")
            appendLine("Technical information")
            includedItems.forEach { item ->
                appendLine("${item.label}: ${item.value}")
            }
        }
    }
}
