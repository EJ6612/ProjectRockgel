package dev.ej6612.projectrockgel.sync.group

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * An invite, as a link (docs/sync-protocol.md, "The invite"; SRS R11.2b):
 *
 * - Server-first groups: `https://<server>/join#v1.<S>`. An ordinary https
 *   address, so any messaging app shows it as a link; opened in a browser
 *   it shows the server's invite page (R11.8f). The secret is after the
 *   "#", which is never sent to a server (R11.6d). The QR code holds the
 *   same link.
 * - The invite page's button: `rockgel://join/v1?server=<server>&s=<S>`.
 * - Wi-Fi-only groups: `rockgel://join/v1?s=<S>`, with no server, shown only
 *   as a QR code on the inviter's phone.
 *
 * @property server the group's server address, without a final "/"; null
 *   for a Wi-Fi-only group's invite.
 */
class InviteLink(val server: String?, val secret: InviteSecret) {

    /** The link to share, or to show as a QR code. */
    fun toLink(): String {
        val s = GroupCrypto.b64(secret.bytes)
        return if (server != null) "$server/join#v1.$s" else "rockgel://join/v1?s=$s"
    }

    /** The form the invite page opens the app with. */
    fun toAppLink(): String {
        val s = GroupCrypto.b64(secret.bytes)
        return if (server != null) {
            "rockgel://join/v1?server=${URLEncoder.encode(server, "UTF-8")}&s=$s"
        } else {
            "rockgel://join/v1?s=$s"
        }
    }

    companion object {
        private const val FRAGMENT_PREFIX = "v1."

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

        // https://<server>/join#v1.<S>
        private fun parseHttps(uri: URI): InviteLink? {
            val fragment = uri.rawFragment ?: return null
            if (!fragment.startsWith(FRAGMENT_PREFIX)) return null
            val secret = secretOrNull(fragment.removePrefix(FRAGMENT_PREFIX)) ?: return null
            val host = uri.rawAuthority?.takeIf { it.isNotEmpty() } ?: return null
            val path = uri.rawPath.orEmpty()
            if (!path.endsWith("/join")) return null
            val base = path.removeSuffix("/join")
            return InviteLink(normalizeServer("https://$host$base"), secret)
        }

        // rockgel://join/v1?server=<server>&s=<S>, or ?s=<S> for Wi-Fi.
        private fun parseApp(link: String): InviteLink? {
            val prefix = "rockgel://join/v1"
            if (!link.lowercase().startsWith(prefix)) return null
            val rest = link.substring(prefix.length)
            if (rest.isNotEmpty() && !rest.startsWith("?")) return null
            val params = rest.removePrefix("?").split("&").filter { it.isNotEmpty() }.associate { pair ->
                val name = pair.substringBefore("=")
                val value = runCatching { URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8") }.getOrNull()
                name to value
            }
            val secret = params["s"]?.let(::secretOrNull) ?: return null
            val server = params["server"]?.let { normalizeServer(it) ?: return null }
            return InviteLink(server, secret)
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
