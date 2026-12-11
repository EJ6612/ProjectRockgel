package dev.ej6612.projectrockgel.sync.group

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the whole server-first flow against a real Rockgel server. Skipped
 * unless ROCKGEL_TEST_SERVER is set, e.g. to a local copy run with
 * ROCKGEL_ADDR=127.0.0.1:18080 (plain http is fine for a test).
 */
class GroupServerTest {

    private val server: String = System.getenv("ROCKGEL_TEST_SERVER").orEmpty()

    /** A plan kept in maps, with the same rules as the app's. */
    private class MemoryPlan(val id: String, var name: String) : PlanData {
        val items = linkedMapOf<Pair<String, String>, ItemChange>()
        private val log = mutableListOf<Pair<Long, ItemChange>>()
        var weddingDate: WeddingDateValue? = null
        var partnerName: String? = null
        private var seq = 0L
        private var clock = 1_765_000_000_000L

        fun edit(table: String, key: String, title: String?) {
            val stamp = Stamp(++clock, 0, id)
            val change = if (title == null) {
                ItemChange(ItemChange.OP_DELETE, table, key, stamp)
            } else {
                ItemChange(ItemChange.OP_UPSERT, table, key, stamp, JsonObject(mapOf("title" to JsonPrimitive(title))))
            }
            items[table to key] = change
            log += ++seq to change
        }

        fun setDate(date: String) {
            weddingDate = WeddingDateValue(date, Stamp(++clock, 0, id))
        }

        fun titles(): Map<String, String?> =
            items.values.filter { it.op == ItemChange.OP_UPSERT }
                .associate { it.key to (it.row?.get("title") as? JsonPrimitive)?.content }

        override suspend fun memberId() = id
        override suspend fun localChanges(afterSeq: Long) =
            LocalChanges(log.filter { it.first > afterSeq }.map { it.second }, weddingDate, seq)
        override suspend fun snapshot() = LocalChanges(items.values.toList(), weddingDate, seq)
        override suspend fun apply(changes: List<ItemChange>, weddingDate: WeddingDateValue?): Int {
            var n = 0
            for (c in changes) {
                clock = maxOf(clock, c.stamp.wallMillis)
                val mine = items[c.table to c.key]
                if (mine == null || c.stamp > mine.stamp) {
                    items[c.table to c.key] = c
                    n++
                }
            }
            if (weddingDate != null) clock = maxOf(clock, weddingDate.stamp.wallMillis)
            if (weddingDate != null && (this.weddingDate == null || weddingDate.stamp > this.weddingDate!!.stamp)) {
                this.weddingDate = weddingDate
                n++
            }
            return n
        }
        override suspend fun myName() = name
        override suspend fun setPartnerName(name: String) {
            partnerName = name
        }
    }

    private fun newId() = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))

    /** Invites [name] as [role] and returns the joined phone's client. */
    private suspend fun join(
        inviter: GroupClient, inviterPlan: MemoryPlan, plan: MemoryPlan, role: Role
    ): GroupClient {
        val link = inviter.createInvite(role)
        val pending = GroupJoin.start(link, plan.name, plan.id)
        assertTrue(GroupJoin.poll(pending) is GroupJoin.Progress.Waiting)

        val inviteId = GroupCrypto.b64(link.secret.id)
        val asked = inviter.checkInvite(inviteId)
        assertTrue("$asked", asked is GroupClient.InviteProgress.Requested)
        asked as GroupClient.InviteProgress.Requested
        assertEquals(plan.name, asked.name)
        // Both phones show the same code (R11.2d).
        assertEquals(pending.code, asked.code)

        val member = inviter.approveInvite(inviteId, inviterPlan)
        assertEquals(role, member.role)

        val approved = GroupJoin.poll(pending)
        assertTrue("$approved", approved is GroupJoin.Progress.Approved)
        GroupJoin.confirm(pending)
        return GroupClient((approved as GroupJoin.Progress.Approved).state, save = {})
    }

    @Test
    fun createInviteJoinAndSync() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val alicePlan = MemoryPlan(newId(), "Alice")
        alicePlan.edit("events", "e1", "Ceremony")
        alicePlan.edit("events", "e2", "Reception")
        alicePlan.setDate("2027-04-17")
        val alice = GroupClient(
            GroupClient.createServerGroup(server, alicePlan.id, alicePlan.name, sentUpToSeq = 2),
            save = {}
        )

        // Bob had planned a little on his own phone before joining.
        val bobPlan = MemoryPlan(newId(), "Bob")
        bobPlan.edit("vendors", "v1", "Florist")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner)

        // Bob gets the snapshot; his own plan merges in and goes to Alice.
        bob.sync(bobPlan)
        assertEquals(mapOf("e1" to "Ceremony", "e2" to "Reception", "v1" to "Florist"), bobPlan.titles())
        assertEquals("2027-04-17", bobPlan.weddingDate?.date)
        assertEquals(listOf("Alice", "Bob"), bob.state.roster.map { it.name })
        alice.sync(alicePlan)
        assertEquals(bobPlan.titles(), alicePlan.titles())
        assertEquals(2, alice.state.roster.size)
        assertTrue(alice.state.myInvites.isEmpty())
        assertEquals("Bob", alicePlan.partnerName)
        assertEquals("Alice", bobPlan.partnerName)

        // A coordinator joins and edits; a viewer joins and only reads.
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator)
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(bob, bobPlan, danPlan, Role.Viewer)
        carol.sync(carolPlan)
        dan.sync(danPlan)
        assertEquals(alicePlan.titles(), carolPlan.titles())
        assertEquals(alicePlan.titles(), danPlan.titles())

        carolPlan.edit("events", "e1", "Ceremony at noon")
        bobPlan.edit("events", "e2", null)
        danPlan.edit("events", "e3", "Viewer's edit") // Dan can't edit: not sent.
        bobPlan.setDate("2027-05-01")
        for ((client, plan) in listOf(carol to carolPlan, bob to bobPlan, dan to danPlan)) {
            client.sync(plan)
        }
        for ((client, plan) in listOf(alice to alicePlan, bob to bobPlan, carol to carolPlan, dan to danPlan)) {
            client.sync(plan)
        }
        val expected = mapOf("e1" to "Ceremony at noon", "v1" to "Florist")
        for (plan in listOf(alicePlan, bobPlan, carolPlan)) {
            assertEquals(plan.name, expected, plan.titles())
            assertEquals(plan.name, "2027-05-01", plan.weddingDate?.date)
        }
        assertEquals(expected + ("e3" to "Viewer's edit"), danPlan.titles())
        assertEquals(4, alice.state.roster.size)
        assertEquals(4, dan.state.roster.size)

        // A second partner invite is refused: the group has two (R11.1b).
        try {
            alice.createInvite(Role.Partner)
            throw AssertionError("a third partner was invited")
        } catch (e: InviteNotAllowedException) {
            assertEquals(InviteNotAllowedException.Reason.RoleFull, e.reason)
        }
        // Viewers don't invite.
        try {
            dan.createInvite(Role.Viewer)
            throw AssertionError("a viewer invited")
        } catch (e: InviteNotAllowedException) {
            assertEquals(InviteNotAllowedException.Reason.NotAllowed, e.reason)
        }
        assertNotNull(alice.state.lastSyncAt)
    }

    @Test
    fun removeLeaveAndReplaceALostPhone() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val alicePlan = MemoryPlan(newId(), "Alice")
        alicePlan.edit("events", "e1", "Ceremony")
        val alice = GroupClient(GroupClient.createServerGroup(server, alicePlan.id, "Alice", 0), save = {})
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner)
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator)
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer)
        val everyone = listOf(alice to alicePlan, bob to bobPlan, carol to carolPlan, dan to danPlan)
        everyone.forEach { (client, plan) -> client.sync(plan) }
        assertTrue(everyone.all { (client, _) -> client.state.roster.size == 4 })

        // Alice removes Dan, the viewer: everyone else moves to epoch 2.
        alice.removeMember(danPlan.id, alicePlan)
        assertEquals(2, alice.state.epoch)
        assertEquals(null, alice.state.removal)
        for ((client, plan) in listOf(bob to bobPlan, carol to carolPlan, dan to danPlan)) client.sync(plan)
        assertEquals(2, bob.state.epoch)
        assertEquals(2, carol.state.epoch)
        assertEquals(listOf("Alice", "Bob", "Carol"), bob.state.roster.map { it.name })
        assertTrue("Dan should find he was removed", dan.state.removed)

        // Sync carries on without Dan.
        carolPlan.edit("events", "e2", "First dance")
        carol.sync(carolPlan)
        alice.sync(alicePlan)
        bob.sync(bobPlan)
        assertEquals(mapOf("e1" to "Ceremony", "e2" to "First dance"), bobPlan.titles())
        assertEquals(alicePlan.titles(), bobPlan.titles())
        assertTrue(danPlan.titles()["e2"] == null)

        // Carol leaves; the partner with the lower member id removes her at its next sync.
        carol.leave(carolPlan)
        assertTrue(carol.state.removed)
        alice.sync(alicePlan)
        bob.sync(bobPlan)
        alice.sync(alicePlan)
        bob.sync(bobPlan)
        assertEquals(3, alice.state.epoch)
        assertEquals(3, bob.state.epoch)
        assertEquals(listOf("Alice", "Bob"), alice.state.roster.map { it.name })
        assertEquals(listOf("Alice", "Bob"), bob.state.roster.map { it.name })
        assertTrue(alice.state.left.isEmpty())

        // Bob loses his phone: Alice removes it, which frees the partner
        // place, and invites his new phone, which gets the whole plan.
        try {
            alice.createInvite(Role.Partner)
            throw AssertionError("a third partner was invited")
        } catch (e: InviteNotAllowedException) {
            assertEquals(InviteNotAllowedException.Reason.RoleFull, e.reason)
        }
        alice.removeMember(bobPlan.id, alicePlan)
        bob.sync(bobPlan)
        assertTrue("The lost phone is shut out", bob.state.removed)
        val newBobPlan = MemoryPlan(newId(), "Bob")
        val newBob = join(alice, alicePlan, newBobPlan, Role.Partner)
        newBob.sync(newBobPlan)
        assertEquals(alicePlan.titles(), newBobPlan.titles())
        assertEquals(4, newBob.state.epoch)

        // The lost phone can't read or send any more.
        bobPlan.edit("events", "e1", "Hijacked")
        bob.sync(bobPlan)
        alice.sync(alicePlan)
        assertEquals("Ceremony", alicePlan.titles()["e1"])
    }

    @Test
    fun declinedJoinIsGone() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())
        val alicePlan = MemoryPlan(newId(), "Alice")
        val alice = GroupClient(GroupClient.createServerGroup(server, alicePlan.id, "Alice", 0), save = {})
        val link = alice.createInvite(Role.Viewer)
        val pending = GroupJoin.start(link, "Eve", newId())
        val inviteId = GroupCrypto.b64(link.secret.id)
        assertTrue(alice.checkInvite(inviteId) is GroupClient.InviteProgress.Requested)
        alice.declineInvite(inviteId)
        assertTrue(GroupJoin.poll(pending) is GroupJoin.Progress.Gone)
        assertTrue(alice.checkInvite(inviteId) is GroupClient.InviteProgress.Gone)
        GroupJoin.abandon(pending)
    }
}
