// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync.group

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Runs the whole server-first flow against a real Rockgel server, version 2:
 * accounts, several devices, teams. Skipped unless ROCKGEL_TEST_SERVER is
 * set, e.g. to a local copy run with ROCKGEL_ADDR=127.0.0.1:18080 and
 * ROCKGEL_POW_BITS=8 (plain http is fine for a test). The test makes more
 * accounts than the server's 5 an hour from one address allows, so run it
 * against a copy with that limit raised.
 */
class GroupServerTest {

    private val server: String = System.getenv("ROCKGEL_TEST_SERVER").orEmpty()
    private val database: String = System.getenv("ROCKGEL_TEST_DATABASE").orEmpty()

    /** A plan on one device, kept in maps, with the same rules as the app's. */
    private class MemoryPlan(val id: String, var name: String) : PlanData {
        val items = linkedMapOf<Pair<String, String>, ItemChange>()
        private val log = mutableListOf<Pair<Long, ItemChange>>()
        var weddingDate: WeddingDateValue? = null
        var partnerName: String? = null
        private var seq = 0L
        private var clock = System.currentTimeMillis() - 3_600_000L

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

        override suspend fun deviceId() = id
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
        override suspend fun fillMyName(name: String) {
            if (this.name.isBlank()) this.name = name
        }
    }

    private fun newId() = GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES))

    private val password = "purple tulips at noon"

    /** A new account, signed in on the device of [plan]. Quick key steps: the server can't tell. */
    private fun newAccount(plan: MemoryPlan): AccountState {
        val username = plan.name + GroupCrypto.randomBytes(5).joinToString("") { "%02x".format(it) }
        return Accounts.create(
            server, username, password, AccountCrypto.generateRecoveryCode(), NewDevice(plan.id, "${plan.name}'s phone"),
            iterations = ITERATIONS
        )
    }

    /** Signs [account]'s user in on another device, the one of [plan]. */
    private fun signInAgain(account: AccountState, plan: MemoryPlan): AccountState {
        val progress = Accounts.signIn(server, account.username, password, false, NewDevice(plan.id, "Tablet"), ITERATIONS)
        return (progress as Accounts.SignInProgress.Done).account
    }

    /** The team, written to the account's keyring as the app does. */
    private fun keep(account: AccountState, client: GroupClient): AccountState =
        Accounts.updateKeyring(account) { it.withTeam(client.state.keyringTeam()) }

    /** Invites someone as [role], who asks as [name], and returns the joined device's client. */
    private suspend fun join(
        inviter: GroupClient, inviterPlan: MemoryPlan, plan: MemoryPlan, role: Role, account: AccountState?,
        name: String = plan.name
    ): GroupClient {
        val link = inviter.createInvite(role)
        // (The test server is plain http, which InviteLink.parse refuses, so only the text is checked.)
        assertTrue(link.toLink().contains("/join#v2.${InviteLink.roleName(role)}."))
        val pending = GroupJoin.start(link, name, plan.id, account)
        assertTrue(GroupJoin.poll(pending) is GroupJoin.Progress.Waiting)

        val inviteId = GroupCrypto.b64(link.secret.id)
        val asked = inviter.checkInvite(inviteId)
        assertTrue("$asked", asked is GroupClient.InviteProgress.Requested)
        asked as GroupClient.InviteProgress.Requested
        assertEquals(name, asked.name)
        // Both phones show the same code (R11.2d).
        assertEquals(pending.code, asked.code)

        val member = inviter.approveInvite(inviteId, inviterPlan)
        assertEquals(role, member.role)
        assertEquals(account?.accountId, member.accountId)

        val approved = GroupJoin.poll(pending)
        assertTrue("$approved", approved is GroupJoin.Progress.Approved)
        GroupJoin.confirm(pending)
        return GroupClient((approved as GroupJoin.Progress.Approved).state, save = {})
    }

    private class Team(val server: String) {
        lateinit var alicePlan: MemoryPlan
        lateinit var alice: GroupClient
        lateinit var aliceAccount: AccountState
    }

    private fun startTeam(): Team {
        val team = Team(server)
        team.alicePlan = MemoryPlan(newId(), "Alice")
        team.aliceAccount = newAccount(team.alicePlan)
        team.alice = GroupClient(GroupClient.createServerGroup(team.aliceAccount, "Alice", sentUpToSeq = 0), save = {})
        team.aliceAccount = keep(team.aliceAccount, team.alice)
        return team
    }

    @Test
    fun createInviteJoinAndSync() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val alicePlan = MemoryPlan(newId(), "Alice")
        alicePlan.edit("events", "e1", "Ceremony")
        alicePlan.edit("events", "e2", "Reception")
        alicePlan.setDate("2027-04-17")
        val aliceAccount = newAccount(alicePlan)
        val alice = GroupClient(GroupClient.createServerGroup(aliceAccount, alicePlan.name, sentUpToSeq = 2), save = {})

        // Bob had planned a little on his own phone before joining.
        val bobPlan = MemoryPlan(newId(), "Bob")
        bobPlan.edit("vendors", "v1", "Florist")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))

        // Bob loads the team cloud; his own plan merges in and goes to Alice.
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

        // A coordinator joins and edits; a viewer joins, without an account, and only reads.
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator, newAccount(carolPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(bob, bobPlan, danPlan, Role.Viewer, null)
        assertEquals(danPlan.id, dan.state.myId)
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

    /**
     * A coordinator whose phone has one of the couple's names as its own joins
     * as "Sam": the first syncs keep that name, and a later change of their own
     * name still reaches the team (R11.5a).
     */
    @Test
    fun theNameTypedWhenJoiningStays() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())
        val team = startTeam()
        val samPlan = MemoryPlan(newId(), "Alice")
        val sam = join(team.alice, team.alicePlan, samPlan, Role.Coordinator, newAccount(samPlan), name = "Sam")
        sam.sync(samPlan)
        team.alice.sync(team.alicePlan)
        assertEquals("Sam", sam.state.me?.name)
        assertEquals("Sam", team.alice.state.member(sam.state.myId)?.name)

        samPlan.name = "Samira"
        sam.sync(samPlan)
        team.alice.sync(team.alicePlan)
        assertEquals("Samira", sam.state.me?.name)
        assertEquals("Samira", team.alice.state.member(sam.state.myId)?.name)
    }

    @Test
    fun removeAndLeave() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator, newAccount(carolPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer, null)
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
        assertEquals(EndReason.Gone, dan.state.endReason)

        // Bob's and Carol's inbox send keys moved to epoch 2.
        alice.sync(alicePlan)
        val bobInbox = bob.state.inbox!!
        assertEquals(GroupCrypto.b64(bobInbox.sendKey(2)), alice.state.member(bob.state.myId)!!.inboxSendKey)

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
        repeat(2) {
            alice.sync(alicePlan)
            bob.sync(bobPlan)
        }
        assertEquals(3, alice.state.epoch)
        assertEquals(3, bob.state.epoch)
        assertEquals(listOf("Alice", "Bob"), alice.state.roster.map { it.name })
        assertEquals(listOf("Alice", "Bob"), bob.state.roster.map { it.name })
        assertTrue(alice.state.left.isEmpty())
    }

    @Test
    fun secondDeviceSignOutAndDeletedAccount() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        var bobAccount = newAccount(bobPlan)
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, bobAccount)
        bobAccount = keep(bobAccount, bob)
        bob.sync(bobPlan)
        alice.sync(alicePlan)

        // Bob signs in on his tablet: the team comes from the keyring, the plan
        // from the team cloud (R12.4b). A fresh install: no name yet.
        val tabletPlan = MemoryPlan(newId(), "")
        val tabletAccount = signInAgain(bobAccount, tabletPlan)
        val keyringTeam = tabletAccount.keyring.teams.single()
        assertEquals(bob.state.myId, keyringTeam.memberId)
        val tablet = GroupClient(GroupClient.fromKeyring(tabletAccount, keyringTeam), save = {})
        tablet.sync(tabletPlan)
        assertTrue(tablet.state.deviceAnnounced)
        bob.sync(bobPlan)
        alice.sync(alicePlan)
        assertEquals(2, alice.state.member(bob.state.myId)!!.devices.size)
        assertEquals(listOf("Alice", "Bob"), tablet.state.roster.map { it.name })
        assertEquals(alicePlan.titles(), tabletPlan.titles())
        // The names come with the team, which ends onboarding.
        assertEquals("Bob", tabletPlan.name)
        assertEquals("Alice", tabletPlan.partnerName)

        // An edit on the tablet reaches Alice and Bob's phone, stamped with the tablet's id.
        tabletPlan.edit("events", "e2", "Rehearsal")
        tablet.sync(tabletPlan)
        alice.sync(alicePlan)
        bob.sync(bobPlan)
        assertEquals("Rehearsal", alicePlan.titles()["e2"])
        assertEquals("Rehearsal", bobPlan.titles()["e2"])
        assertEquals(tabletPlan.id, alicePlan.items["events" to "e2"]!!.stamp.deviceId)

        // Bob signs his phone out from the tablet (R12.4e). The team removes the
        // device and moves to a new group secret, keeping both members.
        val api = CloudApi(server)
        api.signOutDevice(tabletAccount.key, bobAccount.deviceId, Accounts.loginKey(tabletAccount, password, ITERATIONS))
        try {
            bob.sync(bobPlan)
            throw AssertionError("the signed-out phone still synced")
        } catch (e: DeviceSignedOutException) {
            assertEquals(EndReason.SignedOut, bob.state.endReason)
        }
        repeat(2) {
            alice.sync(alicePlan)
            tablet.sync(tabletPlan)
        }
        assertEquals(2, alice.state.epoch)
        assertEquals(2, tablet.state.epoch)
        assertEquals(listOf(tabletPlan.id), alice.state.member(bob.state.myId)!!.devices.map { it.id })
        alicePlan.edit("events", "e3", "Brunch")
        alice.sync(alicePlan)
        tablet.sync(tabletPlan)
        assertEquals("Brunch", tabletPlan.titles()["e3"])

        // Bob deletes his account (R12.7): Alice's device removes him at its next sync.
        api.deleteAccount(tabletAccount.key, Accounts.loginKey(tabletAccount, password, ITERATIONS))
        alice.sync(alicePlan)
        assertEquals(listOf("Alice"), alice.state.roster.map { it.name })
        assertEquals(3, alice.state.epoch)
        try {
            tablet.sync(tabletPlan)
            throw AssertionError("a deleted account's device still synced")
        } catch (e: DeviceSignedOutException) {
            // expected
        }
    }

    @Test
    fun newDeviceLoadsThePlanFromTheTeamCloud() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        var bobAccount = newAccount(bobPlan)
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, bobAccount)
        bobAccount = keep(bobAccount, bob)
        bob.sync(bobPlan)
        alice.sync(alicePlan)

        // Bob reinstalls the app and signs in on the fresh install. No other
        // phone is open: the plan and roster come from the team cloud (R12.4b).
        val freshPlan = MemoryPlan(newId(), "")
        val freshAccount = signInAgain(bobAccount, freshPlan)
        val fresh = GroupClient(GroupClient.fromKeyring(freshAccount, freshAccount.keyring.teams.single()), save = {})
        fresh.sync(freshPlan)
        assertEquals(listOf("Alice", "Bob"), fresh.state.roster.map { it.name })
        assertEquals(alicePlan.titles(), freshPlan.titles())
        assertEquals("Bob", freshPlan.name)
        assertTrue(!fresh.state.cloudToLoad)
        // Its device-add put the new device in the roster, on every phone.
        assertTrue(fresh.state.me!!.devices.any { it.id == freshAccount.deviceId })
        // Bob's old install has the device-add; over Wi-Fi, Alice's phone refuses it
        // (only the server vouches for a new device) and doesn't send it on either.
        bob.sync(bobPlan)
        wifiSync(alice, alicePlan, bob, bobPlan)
        assertTrue(alice.state.member(bob.state.myId)!!.devices.none { it.id == freshAccount.deviceId })
        assertTrue(alice.log.waiting(alice.state.epoch, mineOnly = false).none { !it.mine })
        alice.sync(alicePlan)
        assertTrue(alice.state.member(bob.state.myId)!!.devices.any { it.id == freshAccount.deviceId })

        // It syncs like any other device.
        freshPlan.edit("events", "e2", "Dinner")
        fresh.sync(freshPlan)
        alice.sync(alicePlan)
        assertEquals(mapOf("e1" to "Ceremony", "e2" to "Dinner"), alicePlan.titles())
    }

    @Test
    fun startAgainWhenNoPhoneHasThePlan() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        // Alice's team is only her; she reinstalls, so no phone has the plan.
        // She never synced after creating it, so there is no team cloud either.
        val t = startTeam()
        t.alicePlan.edit("events", "e1", "Ceremony")
        val freshPlan = MemoryPlan(newId(), "")
        var freshAccount = signInAgain(t.aliceAccount, freshPlan)
        val oldTeam = freshAccount.keyring.teams.single()
        val waiting = GroupClient(GroupClient.fromKeyring(freshAccount, oldTeam), save = {})
        waiting.sync(freshPlan)
        assertTrue(waiting.state.roster.isEmpty())
        assertTrue(waiting.otherAccounts().isEmpty())

        // She starts again: nobody else is in it, so the old team is deleted from the server.
        waiting.abandon()
        assertTrue(waiting.state.removed)
        freshAccount = Accounts.updateKeyring(freshAccount) { it.withoutTeam(oldTeam.server, oldTeam.memberId) }
        assertTrue(Accounts.refreshKeyring(freshAccount).keyring.teams.isEmpty())
        t.alice.sync(t.alicePlan)
        assertTrue("the old team should be gone", t.alice.state.removed)

        // A new team on the fresh phone, with the same account inbox, takes a partner.
        freshPlan.name = "Alice"
        val again = GroupClient(GroupClient.createServerGroup(freshAccount, "Alice", sentUpToSeq = 0), save = {})
        freshPlan.edit("events", "e2", "Dinner")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(again, freshPlan, bobPlan, Role.Partner, newAccount(bobPlan))
        bob.sync(bobPlan)
        assertEquals(listOf("Alice", "Bob"), bob.state.roster.map { it.name })
        assertEquals(mapOf("e2" to "Dinner"), bobPlan.titles())
    }

    @Test
    fun startingAgainKeepsATeamOthersAreIn() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val bobPlan = MemoryPlan(newId(), "Bob")
        var bobAccount = newAccount(bobPlan)
        val bob = join(t.alice, t.alicePlan, bobPlan, Role.Partner, bobAccount)
        bobAccount = keep(bobAccount, bob)
        bob.sync(bobPlan)
        t.alice.sync(t.alicePlan)

        // Bob reinstalls; the dialog names Alice, whose phone might have the plan.
        val freshPlan = MemoryPlan(newId(), "")
        val freshAccount = signInAgain(bobAccount, freshPlan)
        val waiting = GroupClient(GroupClient.fromKeyring(freshAccount, freshAccount.keyring.teams.single()), save = {})
        waiting.sync(freshPlan)
        assertEquals(listOf(t.aliceAccount.username), waiting.otherAccounts().map { it.username })

        // He starts again anyway: Alice's team carries on.
        waiting.abandon()
        t.alicePlan.edit("events", "e1", "Ceremony")
        t.alice.sync(t.alicePlan)
        assertTrue(!t.alice.state.removed)
        assertEquals(listOf("Alice", "Bob"), t.alice.state.roster.map { it.name })
    }

    @Test
    fun teamCloudMergesAndOnlyEditorsUpdateIt() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer, null)
        for ((client, plan) in listOf(alice to alicePlan, bob to bobPlan, dan to danPlan)) client.sync(plan)
        assertEquals(mapOf("e1" to "Ceremony"), danPlan.titles())

        // Both partners edit. Alice updates the team cloud first, so Bob's
        // update meets a newer copy (409): he merges it and tries again (R11.7b).
        alicePlan.edit("events", "e2", "Dinner")
        bobPlan.edit("events", "e3", "First dance")
        val bobVersion = bob.state.cloudVersion
        alice.sync(alicePlan)
        assertTrue(alice.state.cloudVersion > bobVersion)
        bob.sync(bobPlan)
        assertTrue(!bob.state.cloudPending)

        val api = CloudApi(server)
        val mailbox = alice.state.secret!!.mailboxId
        val copy = api.getCloud(dan.state.device!!.deviceKey, mailbox)!!
        assertEquals(bob.state.cloudVersion, copy.version)
        assertEquals(1, copy.epoch)
        val opened = TeamCloud.open(copy.body, alice.state.secret!!)
        assertTrue(opened.signedByEditorIn(alice.state.roster))
        assertEquals(bob.state.myId, opened.fromId)
        assertEquals(setOf("e1", "e2", "e3"), opened.snapshot.items.map { it.key }.toSet())
        assertEquals(listOf("Alice", "Bob", "Dan"), opened.snapshot.roster.map { it.name })

        // A viewer reads it but can't change it; it never tries (R11.7b).
        try {
            api.putCloud(dan.state.device!!.deviceKey, mailbox, copy.body, copy.version, copy.epoch)
            throw AssertionError("a viewer updated the team cloud")
        } catch (e: ServerException) {
            assertEquals(403, e.status)
        }
        dan.sync(danPlan)
        assertEquals(bobPlan.titles(), danPlan.titles())
        assertEquals(copy.version, api.getCloud(dan.state.device!!.deviceKey, mailbox)!!.version)

        // A copy signed by a viewer's device is refused, even if the server took it.
        val forged = TeamCloud.seal(opened.snapshot, dan.state.signer, 1, alice.state.secret!!)
        assertTrue(!TeamCloud.open(forged, alice.state.secret!!).signedByEditorIn(alice.state.roster))
    }

    @Test
    fun partnerRestoresABackupAndRemovalKeepsBackups() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())
        assumeTrue("ROCKGEL_TEST_DATABASE not set", database.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        alicePlan.setDate("2027-04-17")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator, newAccount(carolPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer, null)
        val everyone = listOf(alice to alicePlan, bob to bobPlan, carol to carolPlan, dan to danPlan)
        everyone.forEach { (client, plan) -> client.sync(plan) }

        // The next day the plan changes: the first update backs up the day before (R11.7e).
        ageCloud(alice.state.secret!!.mailboxId)
        alicePlan.edit("events", "e1", "Ceremony at noon")
        alicePlan.edit("events", "e2", "Dinner")
        alicePlan.setDate("2027-05-01")
        alice.sync(alicePlan)
        val backup = alice.cloudBackups().single()
        assertEquals(1, backup.epoch)

        // Bob removes Dan. The backups move to the new mailbox; the partners
        // keep epoch 1's secret while a backup needs it (R11.7d, R11.7g).
        bob.removeMember(danPlan.id, bobPlan)
        assertEquals(2, bob.state.epoch)
        assertEquals(listOf(1), bob.state.earlierSecrets.map { it.epoch })
        for ((client, plan) in listOf(alice to alicePlan, carol to carolPlan)) client.sync(plan)
        assertEquals(2, alice.state.epoch)
        assertEquals(listOf(backup.id), alice.cloudBackups().map { it.id })
        assertEquals(listOf(1), alice.state.earlierSecrets.map { it.epoch })
        assertEquals(listOf(1), alice.state.keyringTeam().earlierSecrets.map { it.epoch })
        assertTrue(carol.state.earlierSecrets.isEmpty())
        assertTrue(carol.state.keyringTeam().earlierSecrets.isEmpty())
        assertTrue(alice.canOpen(backup))
        assertEquals(2, CloudApi(server).getCloud(alice.state.device!!.deviceKey, alice.state.secret!!.mailboxId)!!.epoch)

        // Only a partner restores.
        try {
            carol.restoreBackup(backup, carolPlan)
            throw AssertionError("the coordinator restored a backup")
        } catch (e: InviteNotAllowedException) {
            assertEquals(InviteNotAllowedException.Reason.NotAllowed, e.reason)
        }

        // Carol adds an event, then Alice restores the backup for the whole team (R11.7f).
        carolPlan.edit("events", "e3", "Photos")
        carol.sync(carolPlan)
        alice.restoreBackup(backup, alicePlan)
        val restored = mapOf("e1" to "Ceremony")
        assertEquals(restored, alicePlan.titles())
        assertEquals("2027-04-17", alicePlan.weddingDate?.date)
        for ((client, plan) in listOf(bob to bobPlan, carol to carolPlan)) {
            client.sync(plan)
            assertEquals(plan.name, restored, plan.titles())
            assertEquals(plan.name, "2027-04-17", plan.weddingDate?.date)
            assertEquals(backup.day, client.takeRestoredDay())
        }
        assertNull(alice.takeRestoredDay())

        // Changes after the restore win as usual.
        carolPlan.edit("events", "e4", "Toast")
        carol.sync(carolPlan)
        alice.sync(alicePlan)
        assertEquals(restored + ("e4" to "Toast"), alicePlan.titles())
    }

    @Test
    fun wifiSyncWithoutTheServer() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator, newAccount(carolPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer, null)
        val everyone = listOf(alice to alicePlan, bob to bobPlan, carol to carolPlan, dan to danPlan)
        everyone.forEach { (client, plan) -> client.sync(plan) }

        // At the venue, with no signal: Alice and Bob edit, and sync over Wi-Fi (R13.3b).
        alicePlan.edit("events", "e2", "Dinner")
        bobPlan.edit("events", "e3", "First dance")
        bobPlan.name = "Bobby"
        val (toBob, toAlice) = wifiSync(alice, alicePlan, bob, bobPlan)
        assertTrue("$toBob", toBob is WifiExchange.Outcome.Synced)
        assertTrue("$toAlice", toAlice is WifiExchange.Outcome.Synced)
        val both = mapOf("e1" to "Ceremony", "e2" to "Dinner", "e3" to "First dance")
        assertEquals(both, alicePlan.titles())
        assertEquals(both, bobPlan.titles())
        // The viewer gets Alice's change from Bob's phone, still signed by Alice (R13.4b).
        wifiSync(dan, danPlan, bob, bobPlan)
        assertEquals(both, danPlan.titles())
        // A second sync brings nothing new.
        val again = wifiSync(alice, alicePlan, bob, bobPlan).first as WifiExchange.Outcome.Synced
        assertTrue(again.received.isEmpty())

        // Back online, Bob's phone sends on what it got over Wi-Fi (A sync, step 5),
        // so Carol gets Alice's change though Alice hasn't synced.
        bob.sync(bobPlan)
        carol.sync(carolPlan)
        assertEquals(both, carolPlan.titles())
        alice.sync(alicePlan)
        assertEquals(both, alicePlan.titles())
        assertTrue(alice.log.waiting(alice.state.epoch, mineOnly = false).isEmpty())
        // Bob's name changed only on his phone, and his hello said so (R13.5a); the team cloud has everything.
        assertEquals("Bobby", alicePlan.partnerName)
        val copy = CloudApi(server).getCloud(carol.state.device!!.deviceKey, carol.state.secret!!.mailboxId)!!
        assertEquals(both.keys, TeamCloud.open(copy.body, carol.state.secret!!).snapshot.items.map { it.key }.toSet())

        // Alice removes Dan while Bob is away from the server. Over Wi-Fi, her
        // phone finds Bob's by the old epoch's tag and passes on his rekey (R13.5c).
        alice.removeMember(danPlan.id, alicePlan)
        assertEquals(2, alice.state.epoch)
        val passed = wifiSync(alice, alicePlan, bob, bobPlan)
        assertTrue("${passed.first}", passed.first is WifiExchange.Outcome.PassedRekey)
        assertTrue("${passed.second}", passed.second is WifiExchange.Outcome.GotRekey)
        assertEquals(2, bob.state.epoch)
        assertEquals(listOf("Alice", "Bobby", "Carol"), bob.state.roster.map { it.name })
        // Then they sync on the new epoch's tag.
        alicePlan.edit("events", "e4", "Toast")
        wifiSync(alice, alicePlan, bob, bobPlan)
        assertEquals("Toast", bobPlan.titles()["e4"])

        // Dan, removed, still has the old key: his hello fails Alice's check, and he gets nothing.
        val refused = wifiSync(alice, alicePlan, dan, danPlan)
        assertEquals(WifiExchange.Outcome.Refused, refused.first)
        assertNull(danPlan.titles()["e4"])

        // Bob finishes moving at his next online sync, and loads the new team cloud.
        bob.sync(bobPlan)
        assertTrue(!bob.state.rekeyFollowUp)
        assertTrue(!bob.state.cloudToLoad)
        assertEquals(alicePlan.titles(), bobPlan.titles())
    }

    /**
     * One Wi-Fi sync, as after [a]'s phone found [b]'s service: [a] connects
     * over a loopback socket with the key for the tag [b] announces.
     *
     * @return what each side made of it, after applying it.
     */
    private suspend fun wifiSync(
        a: GroupClient, aPlan: MemoryPlan, b: GroupClient, bPlan: MemoryPlan
    ): Pair<WifiExchange.Outcome, WifiExchange.Outcome> = coroutineScope {
        for ((client, plan) in listOf(a to aPlan, b to bPlan)) {
            client.prepareWifi(plan)
            client.prepareWifiSnapshot(plan)
        }
        val bKeys = b.wifiKeys()!!
        val key = a.wifiKeys()!!.lookFor[bKeys.announce] ?: throw AssertionError("not looking for that tag")
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            val serverSide = async(Dispatchers.IO) {
                listener.accept().use { runCatching { WifiExchange(b).asServer(it, bKeys.key, bKeys.announce) } }
            }
            val clientSide = async(Dispatchers.IO) {
                Socket(InetAddress.getLoopbackAddress(), listener.localPort).use {
                    runCatching { WifiExchange(a).asClient(it, key, bKeys.announce) }
                }
            }
            val outcomes = clientSide.await().getOrElse { WifiExchange.Outcome.Refused } to
                    serverSide.await().getOrElse { WifiExchange.Outcome.Refused }
            a.finishWifi(outcomes.first, aPlan)
            b.finishWifi(outcomes.second, bPlan)
            outcomes
        }
    }

    /**
     * Makes the server treat the team cloud's last change as yesterday's,
     * so its next update first backs it up (R11.7e). Needs the test
     * server's database, ROCKGEL_TEST_DATABASE, e.g.
     * postgres://rockgel:rockgel@127.0.0.1:55432/rockgel, and psql.
     */
    private fun ageCloud(mailbox: ByteArray) {
        val hex = mailbox.joinToString("") { "%02x".format(it) }
        val sql = "UPDATE team_clouds SET updated_at = updated_at - interval '1 day' WHERE mailbox_id = '\\x$hex'"
        val process = ProcessBuilder("psql", database, "-v", "ON_ERROR_STOP=1", "-qc", sql).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        assertEquals(output, 0, process.waitFor())
    }

    @Test
    fun approvalPasswordAndKeyring() {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())
        val phonePlan = MemoryPlan(newId(), "Erin")
        val recoveryCode = AccountCrypto.generateRecoveryCode()
        val username = "Erin" + GroupCrypto.randomBytes(5).joinToString("") { "%02x".format(it) }
        val phone = Accounts.create(server, username, password, recoveryCode, NewDevice(phonePlan.id, "Phone"), ITERATIONS)
        val api = CloudApi(server)
        api.setRequireApproval(phone.key, true, null)

        // A new device waits for the phone's approval, with the same code on both (R12.5).
        val tablet = NewDevice(newId(), "Tablet")
        val progress = Accounts.signIn(server, username, password, false, tablet, ITERATIONS)
        val pending = (progress as Accounts.SignInProgress.NeedsApproval).pending
        assertNull(Accounts.poll(pending))
        val request = api.approvals(phone.key).single()
        assertEquals(pending.code, request.code)
        assertEquals("Tablet", request.name)
        api.answerApproval(phone.key, request.id, true)
        val tabletAccount = Accounts.poll(pending)!!
        assertEquals(phone.keyring, tabletAccount.keyring)
        assertEquals(2, api.account(phone.key).devices.size)

        // A wrong password is refused.
        try {
            Accounts.signIn(server, username, "not the password", false, NewDevice(newId(), "X"), ITERATIONS)
            throw AssertionError("signed in with a wrong password")
        } catch (e: ServerException) {
            assertTrue(e.isUnauthorized)
        }

        // Two devices change the keyring from the same version: neither change is lost.
        val record = GroupRecord(SyncMethod.ServerFirst, server, 1)
        val one = Accounts.updateKeyring(phone) { it.withTeam(KeyringTeam(record, server, Role.Partner, "m1", "s", 1)) }
        val two = Accounts.updateKeyring(tabletAccount) { it.withTeam(KeyringTeam(record, server, Role.Partner, "m2", "s", 1)) }
        assertEquals(setOf("m1", "m2"), two.keyring.teams.map { it.memberId }.toSet())
        assertEquals(two.keyring, Accounts.refreshKeyring(one).keyring)

        // The recovery code needs no approval, and sets a new password; other devices stay signed in.
        val lost = Accounts.signIn(server, username, recoveryCode.lowercase(), true, NewDevice(newId(), "New phone"), ITERATIONS)
        val recovered = (lost as Accounts.SignInProgress.Done).account
        Accounts.changePassword(recovered, recoveryCode, true, "a brand new password", ITERATIONS)
        val again = Accounts.signIn(server, username, "a brand new password", true.not(), NewDevice(newId(), "Y"), ITERATIONS)
        assertTrue(again is Accounts.SignInProgress.NeedsApproval)
        assertEquals(3, api.account(phone.key).devices.size)

        api.deleteAccount(phone.key, Accounts.loginKey(phone, "a brand new password", ITERATIONS))
    }

    @Test
    fun declinedJoinIsGone() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())
        val t = startTeam()
        val link = t.alice.createInvite(Role.Viewer)
        val pending = GroupJoin.start(link, "Eve", newId(), null)
        val inviteId = GroupCrypto.b64(link.secret.id)
        assertTrue(t.alice.checkInvite(inviteId) is GroupClient.InviteProgress.Requested)
        t.alice.declineInvite(inviteId)
        assertTrue(GroupJoin.poll(pending) is GroupJoin.Progress.Gone)
        assertTrue(t.alice.checkInvite(inviteId) is GroupClient.InviteProgress.Gone)
        GroupJoin.abandon(pending)
    }

    /**
     * A phone drops a message that doesn't decrypt, has a bad signature, is
     * from someone not in the roster or from another epoch, or that the
     * sender's role may not send (R11.6e), even when the server delivers it:
     * here a partner's own device key posts every forged message, as a
     * server or a stolen key could. A replayed message changes nothing.
     */
    @Test
    fun forgedAndReplayedMessagesAreDropped() = runBlocking {
        assumeTrue("ROCKGEL_TEST_SERVER not set", server.isNotEmpty())

        val t = startTeam()
        val alice = t.alice
        val alicePlan = t.alicePlan
        alicePlan.edit("events", "e1", "Ceremony")
        val bobPlan = MemoryPlan(newId(), "Bob")
        val bob = join(alice, alicePlan, bobPlan, Role.Partner, newAccount(bobPlan))
        val carolPlan = MemoryPlan(newId(), "Carol")
        val carol = join(alice, alicePlan, carolPlan, Role.Coordinator, newAccount(carolPlan))
        val danPlan = MemoryPlan(newId(), "Dan")
        val dan = join(alice, alicePlan, danPlan, Role.Viewer, null)
        val everyone = listOf(alice to alicePlan, bob to bobPlan, carol to carolPlan, dan to danPlan)
        everyone.forEach { (client, plan) -> client.sync(plan) }
        bob.sync(bobPlan)
        assertEquals(mapOf("e1" to "Ceremony"), bobPlan.titles())
        val epoch = bob.state.epoch
        val roster = bob.state.roster

        val api = CloudApi(server)
        val secret = alice.state.secret!!
        val postingKey = alice.state.device!!.deviceKey
        var wall = 1_900_000_000_000L // later than any real edit, so a forged change would win
        fun change(key: String, title: String, signer: Envelopes.Signer, stampDevice: ByteArray = signer.deviceId) =
            encodePayload(
                ChangesPayload(listOf(ItemChange(ItemChange.OP_UPSERT, "events", key, Stamp(++wall, 0, GroupCrypto.b64(stampDevice)),
                    JsonObject(mapOf("title" to JsonPrimitive(title))))))
            )
        fun body(inner: ByteArray, signer: Envelopes.Signer, epoch: Int = alice.state.epoch) =
            Envelopes.forMailbox(inner, signer, epoch, secret.mailboxId, secret.encryptKey)
        fun post(body: ByteArray) = api.send(postingKey, secret.mailboxId, body)
        val aliceSigner = alice.state.signer
        val stranger = GroupCrypto.newKeyPair()

        // 1. Signed with a key that isn't the claimed device's.
        post(body(change("e1", "Bad signature", aliceSigner), Envelopes.Signer(aliceSigner.memberId, aliceSigner.deviceId, stranger.private)))
        // 2. From a member who isn't in the roster.
        val outsider = Envelopes.Signer(GroupCrypto.randomBytes(ID_BYTES), GroupCrypto.randomBytes(ID_BYTES), stranger.private)
        post(body(change("e1", "Not a member", outsider), outsider))
        // 3. From another epoch, ahead or behind.
        post(body(change("e1", "Next epoch", aliceSigner), aliceSigner, epoch + 1))
        post(body(change("e1", "Last epoch", aliceSigner), aliceSigner, epoch - 1))
        // 4. A viewer's edit, signed by the viewer's own device.
        post(body(change("e1", "Viewer's edit", dan.state.signer), dan.state.signer))
        // 5. The coordinator sending a change stamped by another member's device.
        post(body(change("e1", "On Bob's behalf", carol.state.signer, bob.state.deviceIdBytes), carol.state.signer))
        // 6. The coordinator adding a partner to the roster: only partners may (R11.1c).
        val fakePartner = Member(GroupCrypto.b64(GroupCrypto.randomBytes(ID_BYTES)), Role.Partner, "Mallory",
            GroupCrypto.b64(stranger.public.encoded), GroupCrypto.b64(stranger.public.encoded))
        post(body(encodePayload(RosterPayload.of(RosterPayload.ADD, fakePartner)), carol.state.signer))
        // 7. Signed for another mailbox, then encrypted for this one.
        val elsewhere = Envelopes.sign(change("e1", "Other mailbox", aliceSigner), aliceSigner, epoch, GroupCrypto.randomBytes(32))
        post(GroupCrypto.encrypt(secret.encryptKey, elsewhere, "rockgel/v1".toByteArray() + secret.mailboxId))
        // 8. Changed on the way, and encrypted with the wrong key.
        val tampered = body(change("e1", "Tampered", aliceSigner), aliceSigner)
        tampered[tampered.size - 20] = (tampered[tampered.size - 20].toInt() xor 1).toByte()
        post(tampered)
        post(Envelopes.forMailbox(change("e1", "Wrong key", aliceSigner), aliceSigner, epoch, secret.mailboxId, GroupCrypto.randomBytes(32)))
        // 9. Not JSON at all, and an empty body.
        post(body("not a payload".toByteArray(), aliceSigner))
        post(ByteArray(1))
        // 10. A genuine change, then a newer one, then the first sent again.
        val older = body(change("e2", "Older", aliceSigner), aliceSigner)
        post(older)
        post(body(change("e2", "Newer", aliceSigner), aliceSigner))
        post(older)
        // 11. A coordinator's rekey to Bob's inbox: only partners move the group to a new secret.
        val bobInbox = bob.state.inbox!!
        val rekey = RekeyPayload(GroupCrypto.b64(GroupCrypto.randomBytes(SECRET_BYTES)), epoch + 1, roster)
        api.send(bobInbox.sendKey(epoch), bobInbox.inboxId,
            Envelopes.forInbox(encodePayload(rekey), carol.state.signer, epoch, bobInbox.inboxId, bob.state.agreementPublicBytes))
        // A partner's rekey on the group mailbox instead of an inbox is ignored too.
        post(body(encodePayload(rekey), aliceSigner))
        // 12. Finally a genuine change, to show Bob read past everything above.
        post(body(change("e3", "Genuine", aliceSigner), aliceSigner))

        bob.sync(bobPlan)
        assertEquals(mapOf("e1" to "Ceremony", "e2" to "Newer", "e3" to "Genuine"), bobPlan.titles())
        assertEquals(epoch, bob.state.epoch)
        assertEquals(roster.map { it.id to it.role }, bob.state.roster.map { it.id to it.role })
        assertEquals(false, bob.state.removed)

        // The others drop the same messages; the coordinator's own phone too.
        carol.sync(carolPlan)
        dan.sync(danPlan)
        assertEquals(bobPlan.titles(), carolPlan.titles())
        assertEquals(bobPlan.titles(), danPlan.titles())
        assertEquals(roster.size, carol.state.roster.size)
    }

    private companion object {
        const val ITERATIONS = 1000
    }
}
