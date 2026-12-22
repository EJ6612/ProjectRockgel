// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException

/**
 * The log of group envelopes ("The log", R13.4): those of the current epoch
 * from the last 30 days that this phone made or received, from the group
 * mailbox or over Wi-Fi, byte for byte. An envelope's id is SHA-256 of its
 * bytes; a phone applies each id once, whichever way it came.
 *
 * It is also the outbox: envelopes this phone made, or received over Wi-Fi,
 * that aren't on the group mailbox yet wait here for the next online sync
 * (A sync, steps 1 and 5).
 *
 * Envelopes are already encrypted with the group's key, so they are kept as
 * they are. With [dir] the log is kept in files there; without, in memory.
 * Safe to use from several threads.
 */
class EnvelopeLog(private val dir: File? = null) {

    /**
     * One envelope.
     *
     * @property id SHA-256 of the body, base64url.
     * @property mine this phone made it.
     * @property received it came over Wi-Fi and was applied here.
     * @property onMailbox it is on the group mailbox (sent or fetched).
     */
    @Serializable
    data class Entry(
        val id: String,
        val epoch: Int,
        val at: Long,
        val mine: Boolean = false,
        val received: Boolean = false,
        val onMailbox: Boolean = false
    )

    private val entries = mutableListOf<Entry>()
    private val memoryBodies = mutableMapOf<String, ByteArray>()

    init {
        dir?.let { d ->
            d.mkdirs()
            val index = File(d, INDEX)
            if (index.exists()) {
                val loaded = runCatching {
                    groupJson.decodeFromString(ListSerializer(Entry.serializer()), index.readText())
                }.getOrDefault(emptyList())
                // An entry whose body is missing (cut short while writing) is dropped.
                entries += loaded.filter { bodyFile(it.id).exists() }
            }
        }
    }

    @Synchronized
    fun entry(id: String): Entry? = entries.firstOrNull { it.id == id }

    /**
     * Adds an envelope of [epoch], or updates the flags of one already here.
     *
     * @return the entry as it now is.
     */
    @Synchronized
    fun add(
        body: ByteArray, epoch: Int, at: Long,
        mine: Boolean = false, received: Boolean = false, onMailbox: Boolean = false
    ): Entry {
        val id = idOf(body)
        val existing = entries.indexOfFirst { it.id == id }
        if (existing >= 0) {
            val old = entries[existing]
            val merged = old.copy(
                mine = old.mine || mine,
                received = old.received || received,
                onMailbox = old.onMailbox || onMailbox
            )
            if (merged != old) {
                entries[existing] = merged
                saveIndex()
            }
            return merged
        }
        val entry = Entry(id, epoch, at, mine, received, onMailbox)
        writeBody(id, body)
        entries += entry
        saveIndex()
        return entry
    }

    @Synchronized
    fun markOnMailbox(id: String) {
        val i = entries.indexOfFirst { it.id == id }
        if (i < 0 || entries[i].onMailbox) return
        entries[i] = entries[i].copy(onMailbox = true)
        saveIndex()
    }

    /** The envelopes of [epoch], in the order they were added. */
    @Synchronized
    fun entries(epoch: Int): List<Entry> = entries.filter { it.epoch == epoch }

    /** Envelopes of [epoch] not yet on the group mailbox; with [mineOnly], only this phone's. */
    @Synchronized
    fun waiting(epoch: Int, mineOnly: Boolean): List<Entry> =
        entries.filter { it.epoch == epoch && !it.onMailbox && (!mineOnly || it.mine) }

    /** True if the body of envelope [id] is still stored. */
    @Synchronized
    fun hasBody(id: String): Boolean = if (dir == null) memoryBodies.containsKey(id) else bodyFile(id).exists()

    @Synchronized
    fun body(id: String): ByteArray? = if (dir == null) memoryBodies[id] else bodyFile(id).takeIf { it.exists() }?.readBytes()

    /** Drops envelopes from before [since] and from any epoch but [epoch]. */
    @Synchronized
    fun prune(epoch: Int, since: Long) {
        val (keep, drop) = entries.partition { it.epoch == epoch && it.at >= since }
        if (drop.isEmpty()) return
        entries.clear()
        entries += keep
        saveIndex()
        drop.forEach { deleteBody(it.id) }
    }

    /** Forgets everything, e.g. when the team ends. */
    @Synchronized
    fun clear() {
        entries.toList().forEach { deleteBody(it.id) }
        entries.clear()
        saveIndex()
    }

    private fun writeBody(id: String, body: ByteArray) {
        if (dir == null) {
            memoryBodies[id] = body
        } else {
            writeAtomically(bodyFile(id), body)
        }
    }

    private fun deleteBody(id: String) {
        if (dir == null) memoryBodies.remove(id) else bodyFile(id).delete()
    }

    private fun saveIndex() {
        val d = dir ?: return
        writeAtomically(File(d, INDEX), groupJson.encodeToString(ListSerializer(Entry.serializer()), entries).toByteArray())
    }

    private fun bodyFile(id: String) = File(dir, "$id.env")

    private fun writeAtomically(file: File, bytes: ByteArray) {
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw IOException("Couldn't save ${file.name}")
        }
    }

    companion object {
        private const val INDEX = "log.json"

        /** How long envelopes are kept: 30 days. */
        const val KEEP_MS = 30 * 24 * 3_600_000L

        /** An envelope's id, SHA-256 of its bytes, base64url. */
        fun idOf(body: ByteArray): String = GroupCrypto.b64(GroupCrypto.sha256(body))

        /** The short id sent in `have`: the first 16 bytes of the id, base64url. */
        fun shortId(id: String): String = GroupCrypto.b64(GroupCrypto.unb64(id).copyOf(16))
    }
}
