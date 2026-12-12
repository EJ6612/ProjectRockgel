// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.ej6612.projectrockgel.model.Vendor

/*
 * Helpers for handing off to other apps: the dialer, messages, email, maps,
 * and the browser. Used by the vendor screens and the Profile tab.
 *
 * Each action uses an Intent and needs no extra permissions. ACTION_DIAL only
 * opens the dialer with the number filled in; the user still taps "call".
 * If no installed app can handle a request, a short message is shown instead
 * of crashing.
 */

/**
 * A row of icon buttons for contacting a vendor (SRS R6.2c to R6.2e, R6.4).
 *
 * Buttons only appear when the vendor has the information they need:
 * - Call: phone number
 * - Text: phone number, and the vendor is marked as textable
 * - Email: email address (only when [showEmail] is true)
 * - Navigate: address
 */
@Composable
fun VendorQuickActions(
    vendor: Vendor,
    modifier: Modifier = Modifier,
    showEmail: Boolean = false
) {
    val context = LocalContext.current

    Row(modifier = modifier) {
        // SRS R6.2c: Call vendor.
        if (vendor.phone.isNotBlank()) {
            FilledTonalIconButton(onClick = { context.dialVendor(vendor.phone) }) {
                Icon(Icons.Filled.Call, contentDescription = "Call ${vendor.name}")
            }
        }

        // SRS R6.2d: Text vendor, only if the vendor accepts texts.
        if (vendor.textable && vendor.phone.isNotBlank()) {
            FilledTonalIconButton(onClick = { context.textVendor(vendor.phone) }) {
                Icon(Icons.Filled.Sms, contentDescription = "Text ${vendor.name}")
            }
        }

        if (showEmail && vendor.email.isNotBlank()) {
            FilledTonalIconButton(onClick = { context.emailVendor(vendor.email) }) {
                Icon(Icons.Filled.Email, contentDescription = "Email ${vendor.name}")
            }
        }

        // SRS R6.2e: Navigate to vendor.
        if (vendor.address.isNotBlank()) {
            FilledTonalIconButton(onClick = { context.navigateToVendor(vendor.address) }) {
                Icon(Icons.Filled.Directions, contentDescription = "Navigate to ${vendor.name}")
            }
        }
    }
}

/** Opens the dialer with the vendor's number filled in. */
fun Context.dialVendor(phone: String) {
    startExternalApp(
        intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)),
        missingAppMessage = "No phone app found"
    )
}

/** Opens a new text message to the vendor's number. */
fun Context.textVendor(phone: String) {
    startExternalApp(
        intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null)),
        missingAppMessage = "No messaging app found"
    )
}

/** Opens a new email to the vendor. */
fun Context.emailVendor(email: String) {
    startExternalApp(
        intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null)),
        missingAppMessage = "No email app found"
    )
}

/** Opens the vendor's address in the user's maps app. */
fun Context.navigateToVendor(address: String) {
    // "geo:0,0?q=<address>" asks the maps app to search for the address.
    startExternalApp(
        intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address))),
        missingAppMessage = "No maps app found"
    )
}

/**
 * Opens a new email in the user's email app with the recipient, subject, and
 * body filled in. The user can still edit everything before sending.
 */
fun Context.composeEmail(to: String, subject: String, body: String) {
    // "mailto:" with no address limits the choice to email apps; the
    // recipient and contents are passed as extras.
    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
        putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }
    startExternalApp(intent = intent, missingAppMessage = "No email app found")
}

/** Opens a web page in the user's browser. */
fun Context.openWebPage(url: String) {
    startExternalApp(
        intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)),
        missingAppMessage = "No browser found"
    )
}

/**
 * Starts another app, or shows a short message if no installed app can handle
 * the request (for example, a tablet with no phone app).
 */
private fun Context.startExternalApp(intent: Intent, missingAppMessage: String) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, missingAppMessage, Toast.LENGTH_SHORT).show()
    }
}
