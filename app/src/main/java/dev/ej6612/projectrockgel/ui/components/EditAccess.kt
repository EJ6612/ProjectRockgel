// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.ui.components

import androidx.compose.runtime.compositionLocalOf

/**
 * Whether the person using this phone may change the plan. False for a
 * viewer in a wedding team, who can only look (SRS R11.1d): screens then
 * hide their add, edit, delete and move controls. True when not in a team.
 * Provided once for the whole app, in AppContent.
 */
val LocalCanEdit = compositionLocalOf { true }
