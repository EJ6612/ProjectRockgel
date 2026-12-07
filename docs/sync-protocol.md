# Project Rockgel partner sync protocol

Version 1. Partner sync keeps two paired phones up to date with each other. This document is
precise enough for another app, such as a future iOS version, to take part. The Android code is
in `app/src/main/java/dev/ej6612/projectrockgel/sync/`.

## Overview

- **Pairing:** two phones share one random **pairing code**, which only ever passes from one
  phone to the other by QR code or by typing it in.
- **Transport today:** the phones find each other on the same Wi-Fi with DNS-SD (mDNS), then
  connect directly over TCP. No server is involved.
- **Encryption:** every message is encrypted and authenticated with keys derived from the
  pairing code. A future relay server could carry the same byte stream (see
  [Relay servers](#relay-servers-future)) without being able to read it.
- **Merging:** each row is merged on its own, and the most recent change wins.

## Pairing

The pairing code has the same alphabet and length as a backup recovery code (see
`backup-format.md`): 24 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`. It is shown in groups
of four and normalized (upper case, no spaces or dashes) before use.

The QR code holds `rockgel-pair:1:<CODE>`. The phone that made the code learns the partner's
device ID from the partner's first connection. A phone is paired with one partner at a time.

## Keys

All keys come from HKDF-SHA256 (RFC 5869):

```
master        = HKDF(ikm = ASCII(normalized code), salt = "rockgel-sync-v1", info = "master", 32)
discoveryTag  = hex(HMAC-SHA256(master, "discovery")[0..8])            # 16 hex characters
c2s, s2c      = HKDF(ikm = master, salt = clientNonce || serverNonce,
                     info = "client to server" | "server to client", 32)
```

The client is the phone that opened the connection. It sends with `c2s` and receives with
`s2c`; the server does the reverse.

## Finding each other (local network)

Each phone listens on a free TCP port. It registers a DNS-SD service of type `_rockgel-sync._tcp`
with two TXT attributes:

| Attribute | Value |
| --- | --- |
| `t` | The pair's `discoveryTag`. |
| `i` | A random value that changes each time the app opens, so a phone can skip its own service. |

When a phone finds a service whose `t` matches its own tag (and whose `i` isn't its own), it
connects to it. Both phones may connect to each other at once; each processes one sync at a time.

On Android 17 and later the app must hold `ACCESS_LOCAL_NETWORK`, which it asks for before
pairing.

## Connection

1. The client sends `"RGS1"` (ASCII) followed by a random 16-byte `clientNonce`.
2. The server replies with `"RGS1"` followed by a random 16-byte `serverNonce`.
3. From here on, every message is a frame:

   ```
   length (4 bytes, big-endian) || AES-256-GCM(key, nonce, plaintext, aad = "RGS1")
   ```

   - `length` covers the ciphertext and its 16-byte tag. It is at most 32 MiB.
   - `nonce` is 12 bytes: four zero bytes, then a 64-bit big-endian counter starting at 0. Each
     direction has its own counter.
   - A frame that fails to decrypt means the other phone has a different pairing code (or the
     data was changed). The connection is then closed.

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
{ "protocol": 1, "deviceId": "3f2a…", "deviceName": "Pixel 8", "sinceSeq": 42 }
```

`sinceSeq` is the highest change number the sender has received from the receiver; 0 asks for
everything. A phone refuses a Hello if `protocol` differs from its own, if `deviceId` is its own,
or if `deviceId` isn't its known partner.

**Changes**

```json
{
  "changes": [
    { "table": "events", "key": "…", "updatedAt": 1765049999000, "deviceId": "3f2a…",
      "deleted": false, "row": { "id": "…", "title": "Ceremony", "...": "..." } }
  ],
  "upToSeq": 57,
  "profile": {
    "profile": { "partnerOneName": "Alex", "partnerTwoName": "Sam", "weddingDate": "2027-04-17" },
    "updatedAt": 1765040000000
  }
}
```

The fields are:

- **`changes`** holds every row the sender changed after `sinceSeq`, except rows whose last
  change came from the receiver.
- **`row`** is in the backup format's fields for that table (see `backup-format.md`), and is
  `null` for a deleted row.
- **`upToSeq`** is the sender's latest change number. The receiver stores it and asks for changes
  after it next time.
- **`profile`** is always sent.

Rows are named as follows:

| `table` | `key` |
| --- | --- |
| `categories`, `vendors`, `checklists`, `checklist_items`, `events` | The row's `id`. |
| `checklist_dates` | `checklistId + "|" + date` |
| `event_vendor_cross_ref` | `eventId + "|" + vendorId` |
| `event_checklist_cross_ref` | `eventId + "|" + checklistId` |
| `vendor_checklist_cross_ref` | `vendorId + "|" + checklistId` |

The theme is not synced; each partner keeps their own.

## Merging

For each received change, the receiver compares it with its own record of that row,
`(updatedAt, deviceId)`. It keeps the change if `updatedAt` is later, or if the times are equal
and `deviceId` is greater. A row it has no record of is always kept. It then saves the change with
the sender's `updatedAt` and `deviceId`, so both phones agree on the row's history.

The receiver saves changes in one transaction, with these rules:

- Saves go parents first (categories, vendors, checklists, items, dates, events, then links), and
  deletions go children first.
- A row that can't be saved, such as an item whose checklist was deleted, is skipped.
- The built-in "Other" category is never deleted.
- Events whose category is missing move to "Other".

The profile is kept if its `updatedAt` is later than the receiver's.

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
- The relay only ever sees `"RGS1"`, the nonces and encrypted frames.

The handshake has no forward secrecy: anyone who records the traffic and later learns the
pairing code could decrypt it. A relay version should add an ephemeral key exchange (X25519) and
raise `protocol`.
