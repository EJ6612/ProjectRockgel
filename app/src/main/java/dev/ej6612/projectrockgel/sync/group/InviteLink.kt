// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * An invite, as a link (docs/sync-protocol.md, "The invite"; SRS R11.2b):
 *
 * - Server-first groups: `https://<server>/join#v2.<role>.<S>`. An ordinary
 *   https address, so any messaging app shows it as a link; opened in a
 *   browser it shows the server's invite page (R11.8f). The secret is after
 *   the "#", which is never sent to a server (R11.6d). The QR code holds the
 *   same link.
 * - The invite page's button: `rockgel://join/v2?server=<server>&r=<role>&s=<S>`.
 * - Wi-Fi-only groups: `rockgel://join/v2?r=<role>&s=<S>`, with no server,
 *   shown only as a QR code on the inviter's phone.
 *
 * The role lets the joiner's app ask for an account before joining as a
 * partner, coordinator or vendor (R12.1a). It isn't secret, and only the
 * role in the welcome counts.
 *
 * @property server the group's server address, without a final "/"; null
 *   for a Wi-Fi-only group's invite.
 */
class InviteLink(val server: String?, val role: Role, val secret: InviteSecret) {

    /** True if the joiner must sign in to an account first (R12.1a). */
    val needsAccount: Boolean get() = server != null && role != Role.Viewer

    /** The link to share, or to show as a QR code. */
    fun toLink(): String {
        val s = GroupCrypto.b64(secret.bytes)
        return if (server != null) "$server/join#v2.${roleName(role)}.$s" else "rockgel://join/v2?r=${roleName(role)}&s=$s"
    }

    /** The form the invite page opens the app with. */
    fun toAppLink(): String {
        val s = GroupCrypto.b64(secret.bytes)
        return if (server != null) {
            "rockgel://join/v2?server=${URLEncoder.encode(server, "UTF-8")}&r=${roleName(role)}&s=$s"
        } else {
            "rockgel://join/v2?r=${roleName(role)}&s=$s"
        }
    }

    companion object {
        private const val FRAGMENT_PREFIX = "v2."

        private val ROLES = mapOf(
            "partner" to Role.Partner, "coordinator" to Role.Coordinator,
            "viewer" to Role.Viewer, "vendor" to Role.Vendor
        )

        fun roleName(role: Role): String = ROLES.entries.first { it.value == role }.key

        /**
         * Reads an invite pasted, scanned or opened in any of its forms.
         * Spaces and line breaks around it (or inside it, from a message app
         * wrapping a long line) are ignored.
         *
         * @return null if it isn't a Rockgel invite this app understands.
         */
        fun parse(text: String): InviteLink? {
            val link = text.filterNot { it.isWhitespace() }
            val uri = try {
                URI(link)
            } catch (e: URISyntaxException) {
                return null
            }
            return when (uri.scheme?.lowercase()) {
                "https" -> parseHttps(uri)
                "rockgel" -> parseApp(link)
                else -> null
            }
        }

        // https://<server>/join#v2.<role>.<S>
        private fun parseHttps(uri: URI): InviteLink? {
            val fragment = uri.rawFragment ?: return null
            if (!fragment.startsWith(FRAGMENT_PREFIX)) return null
            val parts = fragment.removePrefix(FRAGMENT_PREFIX).split(".")
            if (parts.size != 2) return null
            val role = ROLES[parts[0]] ?: return null
            val secret = secretOrNull(parts[1]) ?: return null
            val host = uri.rawAuthority?.takeIf { it.isNotEmpty() } ?: return null
            val path = uri.rawPath.orEmpty()
            if (!path.endsWith("/join")) return null
            val base = path.removeSuffix("/join")
            return InviteLink(normalizeServer("https://$host$base") ?: return null, role, secret)
        }

        // rockgel://join/v2?server=<server>&r=<role>&s=<S>, or with no server for Wi-Fi.
        private fun parseApp(link: String): InviteLink? {
            val prefix = "rockgel://join/v2"
            if (!link.lowercase().startsWith(prefix)) return null
            val rest = link.substring(prefix.length)
            if (rest.isNotEmpty() && !rest.startsWith("?")) return null
            val params = rest.removePrefix("?").split("&").filter { it.isNotEmpty() }.associate { pair ->
                val name = pair.substringBefore("=")
                val value = runCatching { URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8") }.getOrNull()
                name to value
            }
            val secret = params["s"]?.let(::secretOrNull) ?: return null
            val role = params["r"]?.let { ROLES[it] } ?: return null
            val server = params["server"]?.let { normalizeServer(it) ?: return null }
            return InviteLink(server, role, secret)
        }

        private fun secretOrNull(text: String): InviteSecret? =
            runCatching { InviteSecret(GroupCrypto.unb64(text, SECRET_BYTES)) }.getOrNull()

        /**
         * A server address as the apps keep it: https only (R11.11b), with
         * no final "/", query or fragment. Null if it isn't one.
         */
        fun normalizeServer(address: String): String? {
            val trimmed = address.trim().trimEnd('/')
            val uri = try {
                URI(trimmed)
            } catch (e: URISyntaxException) {
                return null
            }
            if (uri.scheme?.lowercase() != "https" || uri.rawAuthority.isNullOrEmpty()) return null
            if (uri.rawQuery != null || uri.rawFragment != null) return null
            return "https://" + uri.rawAuthority.lowercase() + uri.rawPath.orEmpty().trimEnd('/')
        }
    }
}

/**
 * The host of a server address, to show the user, e.g. "rockgel.ej6612.dev"
 * for "https://rockgel.ej6612.dev". The address itself if it has none.
 */
fun serverHost(server: String): String = runCatching { URI(server).host }.getOrNull() ?: server
