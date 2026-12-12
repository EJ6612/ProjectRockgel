# Project Rockgel backup format

Version 1. This is the file that **Backup & restore** writes (SRS R10). It's documented here so that
any app, such as a future iOS version, can read and write the same backups. The Android code that
follows this document is in `app/src/main/java/dev/ej6612/projectrockgel/backup/`.

## The file

A backup is a standard `.zip` file. The app suggests names like `rockgel-backup-2026-12-06.zip`.
Automatic backups are named `rockgel-auto-backup-YYYYMMDD-HHMMSS.zip` (UTC), so they sort by time.

| Entry | When | Contents |
| --- | --- | --- |
| `manifest.json` | Always | What the file is and how the data is stored (below). |
| `data.json` | Not encrypted | Everything in the app, as UTF-8 JSON. |
| `data.json.enc` | Encrypted | `data.json`, encrypted (see [Encryption](#encryption)). |

Readers ignore any other entries. They also set size limits: the Android app refuses a manifest
over 64 KiB, data over 32 MiB, or more than 16 entries.

## manifest.json

```json
{
  "format": "rockgel-backup",
  "version": 1,
  "createdAt": "2026-12-06T15:30:00Z",
  "appVersion": "0.3.0",
  "encryption": {
    "cipher": "AES-256-GCM",
    "kdf": "PBKDF2-HMAC-SHA256",
    "iterations": 100000,
    "salt": "q3c0v7tq2r1Xb6m0Z0b8eA=="
  }
}
```

| Field | Meaning |
| --- | --- |
| `format` | Always `"rockgel-backup"`. Anything else is not a backup. |
| `version` | The format version. A reader refuses versions newer than it knows. |
| `createdAt` | When the backup was made, ISO-8601 in UTC. |
| `appVersion` | The app version that made it. For troubleshooting only. |
| `encryption` | `null` if the data is in `data.json`; otherwise how `data.json.enc` is encrypted. |

A cloud backup (below) has `"encryption": {"cipher": "AES-256-GCM", "kdf": "account-backup-key"}`, with no
`iterations` or `salt`. Readers that don't know a `kdf` value refuse the file as made by a newer app.

## Encryption

Backups are encrypted by default with a **recovery code**. Both methods are standard, and every
platform has them built in: on Android, `javax.crypto`; on iOS, CryptoKit (`AES.GCM`) and
CommonCrypto (`CCKeyDerivationPBKDF`).

**Recovery code.** The code is 24 characters drawn from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`, which
leaves out 0, O, 1 and I. That is 120 random bits. The app shows it in groups of four, e.g.
`ABCD-EFGH-JKLM-NPQR-STUV-WXYZ`. Before use, normalize what the user typed: make it upper case and
remove spaces and dashes.

**Key.** The key is PBKDF2-HMAC-SHA256 over the normalized code's ASCII bytes. Use the manifest's
`salt` (16 random bytes, Base64 with the standard alphabet and padding) and `iterations`. The
output is 32 bytes. Readers should refuse an iteration count outside 1,000 to 10,000,000.

**Cipher.** The cipher is AES-256-GCM with a 16-byte tag. The associated data is the ASCII text
`rockgel-backup-v1`. `data.json.enc` is laid out as:

```
nonce (12 random bytes) || ciphertext || tag (16 bytes)
```

If the tag doesn't check out, the code is wrong or the file was changed. GCM can't tell the two
apart.

Each backup gets a new salt and nonce. The Android app keeps one recovery code per phone, wrapped
by the Android Keystore, so automatic backups can be encrypted without asking. After a restore
with a typed code, it keeps that code.

### Cloud backups (SRS R11.7)

A cloud backup is the same file, uploaded to the server of the user's account
(`POST /v2/backups`, see the server's `docs/cloud-api.md`). It is always encrypted, even when file
backups aren't, and not with the recovery code: **the key is the account's 32-byte `backupKey`**,
from its keyring (the server's `docs/sync-protocol.md`), used as it is, with no derivation. The
cipher, associated data and layout of `data.json.enc` are the same as above. The manifest says
`"kdf": "account-backup-key"`.

The server never has the backup key, so it can't read the backup. Any device signed in to the
account opens the keyring with the password or recovery code, and with it every cloud backup of
the account; a device signed in to another account gets a tag mismatch, which the Android app
reports as a backup of another account. The server keeps the account's three newest backups.

### Reference (Python)

```python
import base64, json, zipfile
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC
from cryptography.hazmat.primitives import hashes

def read_backup(path, code=None):
    with zipfile.ZipFile(path) as z:
        manifest = json.loads(z.read("manifest.json"))
        assert manifest["format"] == "rockgel-backup" and manifest["version"] <= 1
        enc = manifest.get("encryption")
        if enc is None:
            return json.loads(z.read("data.json"))
        sealed = z.read("data.json.enc")
    if enc["kdf"] == "account-backup-key":
        key = code  # a cloud backup: pass the account's 32-byte backup key
    else:
        normalized = code.upper().replace("-", "").replace(" ", "")
        key = PBKDF2HMAC(hashes.SHA256(), 32, base64.b64decode(enc["salt"]),
                         enc["iterations"]).derive(normalized.encode("ascii"))
    plain = AESGCM(key).decrypt(sealed[:12], sealed[12:], b"rockgel-backup-v1")
    return json.loads(plain)
```

## data.json

The file is one JSON object. Every list may be empty or missing. Readers ignore fields they don't
know, so later versions can add fields without changing `version`; changes that older readers
can't handle raise `version`.

Values are written as follows:

- IDs are text, usually UUIDs.
- Dates are `"2027-04-17"`.
- Times are `"15:30"` (seconds may appear, e.g. `"15:30:45"`).
- Date-times are local times with no time zone, e.g. `"2027-04-17T15:30"`.
- Category colours are ARGB as a signed 32-bit number, e.g. `-1544302` for `0xFFE86F92`.
  Wedding colours are `"#RRGGBB"`, e.g. `"#9CAF88"`.

```json
{
  "profile": { "partnerOneName": "Alex", "partnerTwoName": "Sam", "weddingDate": "2027-04-17" },
  "settings": { "theme": "System", "accentColourId": "…" },
  "categories": [ { "id": "other", "name": "Other", "color": -7829368, "emoji": "📌" } ],
  "events": [ {
    "id": "…", "title": "Ceremony", "start": "2027-04-17T15:00", "end": "2027-04-17T15:30",
    "categoryId": "other", "reminderMinutesBefore": 30, "customReminderAt": null,
    "location": "", "notes": ""
  } ],
  "vendors": [ {
    "id": "…", "name": "Florist", "emoji": "💐", "phone": "", "textable": false,
    "email": "", "address": "", "notes": ""
  } ],
  "checklists": [ { "id": "…", "title": "Packing" } ],
  "checklistItems": [ { "id": "…", "checklistId": "…", "title": "Rings", "checked": false, "position": 0 } ],
  "checklistDates": [ { "checklistId": "…", "date": "2027-04-16", "time": "08:15", "remind": true } ],
  "eventVendorLinks": [ { "eventId": "…", "vendorId": "…" } ],
  "eventChecklistLinks": [ { "eventId": "…", "checklistId": "…" } ],
  "vendorChecklistLinks": [ { "vendorId": "…", "checklistId": "…" } ],
  "weddingColours": [
    { "id": "…", "color": "#9CAF88", "name": "Sage", "position": 1765040000000 },
    { "id": "…", "color": "#F4C2C2", "name": "", "position": 1765040060000 }
  ]
}
```

Notes on the fields:

- `profile.partnerOneName` is the name of the person whose phone made the backup ("your name" in
  the app), and `profile.partnerTwoName` is their partner's name.
- `profile.weddingDate` may be `null`.
- `settings.theme` is `"Light"`, `"Dark"` or `"System"`.
- `settings` holds this phone's own settings, which aren't synced.
- `settings.accentColourId` is the `id` of the wedding colour chosen as this phone's accent
  colour (SRS S6.2), or `null` for the usual colours. An ID that isn't in `weddingColours` means
  the usual colours.
- `weddingColours` are the couple's wedding colours (SRS S6.1). The app lets the couple add up to
  10, but a plan can hold more after colours were added on two synced phones at once, so a reader
  keeps them all. They are shown in increasing `position` (the time each was added, in
  milliseconds since 1970), ties by `id`. `name` may be empty. A `color` that isn't `"#RRGGBB"` (or
  `"#RGB"`) makes the backup damaged.
- `weddingColours` and `settings.accentColourId` were added after format version 1 shipped and are
  optional: a reader treats a backup without them as having no wedding colours, and older readers
  ignore them.
- The category with id `"other"` is built in and always exists. A reader adds it if it's missing,
  and moves events whose category is missing into it.
- `reminderMinutesBefore` and `customReminderAt` are `null` when there is no reminder.
- `customReminderAt` is a date-time.
- `textable` means the phone number can receive text messages.
- `checklistDates` holds at most one entry per checklist; `time` may be `null`.
- Every `…Id` in items, dates and links must name a row in the same file.

## Restoring

1. Read `manifest.json`. Refuse the file if it is missing, if `format` is wrong, or if `version`
   is newer than the reader knows.
2. If it's encrypted, try the code you already have, then ask the user for one. A cloud backup
   opens with the signed-in account's backup key instead; there is nothing to ask.
3. Check everything parses (dates, links, unique IDs) before changing anything.
4. Replace all existing data in one transaction. If anything fails, keep what was there.

Restoring replaces everything: it doesn't merge. During onboarding, the backup's profile fills in
the setup form instead of being asked for.
