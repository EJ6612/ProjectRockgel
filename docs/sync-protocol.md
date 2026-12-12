# Project Rockgel partner sync protocol

Version 1. Partner sync keeps two paired phones up to date with each other. This document is
precise enough for another app, such as a future iOS version, to take part. The Android code is
in `app/src/main/java/dev/ej6612/projectrockgel/sync/`.

## Overview

- **Pairing:** the phones agree on a key over the network, and both partners confirm that their
  phones show the same 6-digit comparison code. The phones then share a long random **pairing
  secret**, which they use for every later sync.
- **Transport today:** the phones find each other on the same Wi-Fi with DNS-SD (mDNS), then
  connect directly over TCP. No server is involved.
- **Encryption:** every message is encrypted and authenticated with keys derived from the
  pairing secret. A future relay server could carry the same byte stream (see
  [Relay servers](#relay-servers-future)) without being able to read it.
- **Merging:** each row is merged on its own, and the most recent change wins.

## Pairing

Both phones must be on the same Wi-Fi with the pairing screen open. The pairing works like
Bluetooth's numeric comparison.

**Finding each other.** Each phone listens on a free TCP port and registers a DNS-SD service of
type `_rockgel-pair._tcp`, with a TXT attribute `i` holding a random value. When a phone finds
another phone's service, the one with the lower `i` (compared as text) connects. The other one
waits for the connection. The connecting phone tries up to 5 times, 2 seconds apart, in case the
other phone isn't listening yet. A phone handles one pairing conversation at a time.

Until the codes are shown, the other end could be any device on the network, so a connection that
fails then is ignored and the phone keeps looking. Once the codes are shown, a failure ends
pairing with a message.

**Handshake.** Each phone generates a new P-256 (secp256r1) key pair and a random 16-byte nonce.
Keys are sent as X.509 SubjectPublicKeyInfo DER, each preceded by a 2-byte big-endian length (at
most 256).

1. Client to server: `"RGP1"` (ASCII).
2. Server to client: `commitment = SHA-256(serverKey || serverNonce)` (32 bytes).
3. Client to server: `clientKey` and `clientNonce`.
4. Server to client: `serverKey` and `serverNonce`.
5. The client checks the commitment, and stops if it doesn't match.

Because the server commits to its key before it sees the client's, a phone in the middle gets
exactly one guess at the comparison code: a 1-in-1,000,000 chance.

**Keys.** Both phones then work out the same values:

```
shared     = ECDH(own private key, other public key)                 # 32 bytes
transcript = SHA-256(clientKey || serverKey || clientNonce || serverNonce)
code       = (first 4 bytes of HMAC-SHA256(shared, "comparison code" || transcript), unsigned
              big-endian) mod 1,000,000, written as 6 digits with leading zeros
c2s, s2c   = HKDF(ikm = shared, salt = transcript,
                  info = "pairing client to server" | "pairing server to client", 32)
```

From here on, messages are frames as in [Connection](#connection), with the associated data
`"RGP1"`.

**Messages.** All messages are JSON, sent inside the encrypted channel:

1. Both phones send `{"deviceId": "…", "deviceName": "Pixel 8", "userName": "Alex"}`. `userName` is
   the profile's "your name" on the sender (empty if not set).
2. Both show `code`, the other person's name and their phone's name ("Found Sam's phone, Pixel 8").
   Each user taps **They match** or **No**. No answer within 2 minutes counts as **No** ("Pairing
   timed out"). Cancelling, or leaving the screen or the app, closes the connection.
3. Both send `{"match": true}` (or `false`), then read the other's answer.
4. If both answered `true`, the client sends `{"secret": "<24 characters>"}`. The secret uses the
   backup recovery code's alphabet: 120 random bits.
5. The server checks the secret, stores the pairing, then replies `{"saved": true}`. It replies
   `{"saved": false}` if the secret isn't valid.
6. The client stores the pairing only once `{"saved": true}` arrives.

Each phone stores the secret with the partner's `deviceId`, `deviceName` and `userName`. The screen
then says "Paired with Sam", and the partner's `userName` replaces the partner name in the
profile (see Names below).

Because the client waits for the server, a connection that drops before the server has saved
leaves neither phone paired. If it drops after the server saved but before the reply arrives, only
the server is paired: the client says pairing didn't finish, and pairing again replaces the
server's pairing.

A phone is paired with one partner at a time. If either answer is `false`, or anything fails,
nothing is stored.

## Keys

All keys come from HKDF-SHA256 (RFC 5869):

```
master        = HKDF(ikm = ASCII(pairing secret), salt = "rockgel-sync-v1", info = "master", 32)
discoveryTag  = hex(HMAC-SHA256(master, "discovery" || hour)[0..8])    # 16 hex characters
transcript    = SHA-256(clientNonce || serverNonce || clientKey || serverKey)
shared        = ECDH(own ephemeral private key, other ephemeral public key)
c2s, s2c      = HKDF(ikm = master || shared, salt = transcript,
                     info = "client to server" | "server to client", 32)
```

`hour` is the number of whole hours since 1970-01-01 UTC, as an 8-byte big-endian integer.
`clientKey` and `serverKey` are the connection's ephemeral P-256 public keys (X.509
SubjectPublicKeyInfo encoding).

Mixing in a fresh ECDH secret on every connection gives forward secrecy: someone who records the
traffic and later learns the pairing secret still can't decrypt it. Mixing in `master` means only
the partner can complete the connection.

The client is the phone that opened the connection. It sends with `c2s` and receives with
`s2c`; the server does the reverse.

## Finding each other (local network)

Each phone listens on a free TCP port. It registers a DNS-SD service of type `_rockgel-sync._tcp`
with two TXT attributes:

| Attribute | Value |
| --- | --- |
| `t` | The pair's `discoveryTag` for the current hour. |
| `i` | A random value that changes each time the app opens, so a phone can skip its own service. |

A phone announces the tag for the hour in which its search started, so the tag changes every
hour. Someone watching the network therefore can't follow a phone from one day to the next by its
tag.

When a phone finds a service whose `t` matches its tag for the previous, current or next hour
(allowing for clocks that differ a little) and whose `i` isn't its own, it connects to it. Both
phones may connect to each other at once; the two syncs then run side by side.

A phone only announces itself and looks for its partner after its user taps **Sync now**.
Both partners tap it. Each phone then looks for the other for up to 60 seconds, retrying the
connection every 2 seconds until the partner's phone answers. Both phones stop once one sync has
finished. Nothing is announced on the network at any other time.

If the user leaves the Partner sync screen (or the app) while a sync is running, it carries on in
the background. A notification shows the current step until the sync ends. It appears a second
after leaving, so turning the phone (which briefly leaves and reopens the screen) doesn't flash it. It is then replaced by
"Sync complete" (or "Sync didn't finish", with the reason). Coming back to the screen removes the
notification. While the app is in the background, an expedited WorkManager job keeps it running
until the sync ends.

Anyone on the network can see a pair's tag and announce it from another device. So a phone tries
every device announcing its tag (up to 8 at once), each with its own retries, rather than only
the first. A device that answers but fails the check (its first message doesn't decrypt, or its
Hello names a different phone) isn't tried again in that sync. A device that doesn't answer is
retried, because the partner's phone may still be getting ready.

Each phone names its service `Rockgel-<i>`, so two phones' names never clash. Found services are
looked up one at a time, because older Android versions fail a lookup started while another is
running. A phone skips its own announcement by name before looking it up. It connects to an IPv4
address if the partner has one.

On Android 17 and later the app must hold `ACCESS_LOCAL_NETWORK`, which it asks for before
pairing.

## Connection

1. The client sends `"RGS1"` (ASCII), a random 16-byte `clientNonce`, then `clientKey` as a block
   (2-byte big-endian length, then the bytes; at most 256 bytes).
2. The server replies with `"RGS1"`, a random 16-byte `serverNonce`, then `serverKey` as a block.
3. From here on, every message is a frame:

   ```
   length (4 bytes, big-endian) || AES-256-GCM(key, nonce, plaintext, aad = "RGS1")
   ```

   - `length` covers the ciphertext and its 16-byte tag. It is at most 32 MiB.
   - `nonce` is 12 bytes: four zero bytes, then a 64-bit big-endian counter starting at 0. Each
     direction has its own counter.
   - A frame that fails to decrypt means the other phone has a different pairing secret (or the
     data was changed). The connection is then closed.

**Until the other phone proves itself** (its first frame decrypts and its `hello` names the
partner), anyone on the network could be on the other end, so the server limits what it gives
them:

- At most one incoming connection from each device (IP address) is handled at once, and at most 2
  in all; more are closed straight away. A future group with more members (such as a wedding
  planner or read-only members) would raise the total to the number of other members.
- Each read waits at most 5 seconds (30 seconds once the partner is proven).
- The first frame may be at most 4 KiB. The length is checked before any memory is set aside.
- A stranger's failed attempt doesn't change the sync status shown to the user.

Pairing connections follow the same rules until the `PairingHello` arrives; then reads may wait
up to 2 minutes while the two people compare codes, and frames stay at most 4 KiB.

## Messages

Messages are UTF-8 JSON. Unknown fields are ignored. The client speaks first at each step, so
both phones never wait to send at the same time:

| Step | Client | Server |
| --- | --- | --- |
| 1 | sends Hello | receives Hello |
| 2 | receives Hello | sends Hello |
| 3 | sends Changes | receives Changes |
| 4 | receives Changes | sends Changes |

Each phone then saves the other's changes and closes the connection.

**Hello**

```json
{ "protocol": 1, "deviceId": "3f2a…", "deviceName": "Pixel 8", "userName": "Alex", "sinceSeq": 42 }
```

`userName` and `deviceName` update the names stored for the partner, in case either changed. Both
are cut to 100 characters, here and in pairing, so a hello always fits in the 4 KiB first message.
`userName` also replaces the partner name in the receiver's profile (see Names below).

`sinceSeq` is the highest change number the sender has received from the receiver; 0 asks for
everything. A phone refuses a Hello if `deviceId` is its own, if `deviceId` isn't its known
partner, or if `protocol` differs from its own. The protocol is checked after the partner is
proven, so a different version is reported as "Update the app on both phones" rather than as the
partner not being found.

**Changes**

```json
{
  "changes": [
    { "table": "events", "key": "…", "updatedAt": 1765049999000, "deviceId": "3f2a…",
      "deleted": false, "row": { "id": "…", "title": "Ceremony", "...": "..." } }
  ],
  "upToSeq": 57,
  "weddingDate": { "date": "2027-04-17", "updatedAt": 1765040000000 }
}
```

The fields are:

- **`changes`** holds every row the sender changed after `sinceSeq`, except rows whose last
  change came from the receiver.
- **`row`** is in the backup format's fields for that table (see `backup-format.md`), and is
  `null` for a deleted row.
- **`upToSeq`** is the sender's latest change number. The receiver stores it and asks for changes
  after it next time.
- **`weddingDate`** is always sent. `date` is `null` if it isn't set, and `updatedAt` is when the
  date last changed.

Rows are named as follows:

| `table` | `key` |
| --- | --- |
| `categories`, `vendors`, `checklists`, `checklist_items`, `events`, `wedding_colours` | The row's `id`. |
| `checklist_dates` | `checklistId + "|" + date` |
| `event_vendor_cross_ref` | `eventId + "|" + vendorId` |
| `event_checklist_cross_ref` | `eventId + "|" + checklistId` |
| `vendor_checklist_cross_ref` | `vendorId + "|" + checklistId` |

The theme and the accent colour are not synced; each partner keeps their own. The accent is
chosen from the synced wedding colours, by ID. If the partner deletes that colour, the usual colours
come back.

A receiver skips a `table` it doesn't know, so an older app ignores the wedding colours.

## Merging

For each received change, the receiver compares it with its own record of that row,
`(updatedAt, deviceId)`. It keeps the change if `updatedAt` is later, or if the times are equal
and `deviceId` is greater. A row it has no record of is always kept. It then saves the change with
the sender's `updatedAt` and `deviceId`, so both phones agree on the row's history.

The receiver saves changes in one transaction, with these rules:

- Saves go parents first (categories, vendors, checklists, items, dates, events, links, then
  wedding colours), and
  deletions go children first.
- A row that can't be saved, such as an item whose checklist was deleted, is skipped.
- The built-in "Other" category is never deleted.
- Events whose category is missing move to "Other".

The wedding date is kept if its `updatedAt` is later than the receiver's. A `null` date, or one
that can't be read, is ignored: the profile always needs a date.

**Names:** each person sets their own name, on their own phone. While paired:

- A phone sends its user's own name (`userName`) when pairing and in every Hello.
- The receiver saves it as the partner's name in its profile, replacing whatever was typed there.
  It is never merged by time.
- The partner's name can't be edited while paired. After unpairing it can be edited again, and it
  keeps the last name received until then.

For example, phone 1 has "Rocky" as your name and "Lovely" as your partner's name. Phone 2 has
"Albert" and "Rockie". After pairing, phone 1's partner name is "Albert" and phone 2's is "Rocky".

**Clocks:** each phone stamps its own changes with the later of its clock and the row's previous
`updatedAt` plus 1 ms. An edit therefore always beats the version it replaced, even when the
partner's clock is ahead.

**Change numbers:** each phone keeps a running count (`seq`) of changes recorded on it, including
those it saved from the partner. A sync only exchanges changes since the last one.

## Relay servers (future)

The connection is a plain byte stream, so a relay server can sit in the middle:

- Both phones would connect to the relay.
- The relay would match them by a value derived from `master`, such as another HMAC label, and
  pass bytes through.
- Pairing would still happen on the same Wi-Fi, so the comparison code keeps a relay from
  standing in the middle.
- The relay only ever sees `"RGS1"`, the nonces, the ephemeral public keys and encrypted frames.
  Because each connection has its own ECDH secret, recorded traffic stays private even if the
  pairing secret leaks later.
