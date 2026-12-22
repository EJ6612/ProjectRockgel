# Requirements

What the Android app (Kotlin, Jetpack Compose) has done of the [Project Rockgel SRS](#source), and what is left: every launch day
requirement (R1–R16) and stretch requirement (S1–S11), broken down to its numbered parts.

| Status | Meaning |
|---|---|
| ✅ Done | Built and working in this repository |
| 🚧 In progress | Partly built, or built but not yet checked against its success measure |
| ⬜ Not started | Not built yet |
| ➖ | Belongs to another repository (the server or the iOS app), left out of the counts |

**Source:** SRS "Project Rockgel requirements", revised 21 (19 December 2026). Status as of
version 0.5.2.

**Kept up to date with every pull request.** A pull request that builds, changes or removes anything a
requirement covers changes its rows below in the same pull request. Then run
`python3 scripts/requirements.py` to rewrite the summary, and commit both. The
[Requirements check](.github/workflows/requirements.yml) runs on every pull request: it fails if the summary
doesn't match the rows, or if `REQUIREMENTS.md` wasn't changed and the pull request description doesn't say
`Requirements: no change`. When the SRS is revised, update the rows and the source line above.

## Summary

<!-- summary:start -->
| | ✅ Done | 🚧 In progress | ⬜ Not started |
|---|---|---|---|
| Launch day requirements | 142 | 14 | 20 |
| Stretch requirements | 6 | 0 | 32 |

**Launch day requirements**

| ID | Requirement | Status | Done |
|---|---|---|---|
| [R1](#r1--app-shell-and-navigation) | App shell and navigation | 🚧 In progress | 2 of 3 |
| [R2](#r2--onboarding-and-profile) | Onboarding and profile | ✅ Done | 7 of 7 |
| [R3](#r3--events) | Events | ✅ Done | 3 of 3 |
| [R4](#r4--day-view-schedule) | Day-view schedule | 🚧 In progress | 11 of 12 |
| [R5](#r5--categories) | Categories | ✅ Done | 5 of 5 |
| [R6](#r6--vendors) | Vendors | ✅ Done | 4 of 4 |
| [R7](#r7--checklists) | Checklists | ✅ Done | 4 of 4 |
| [R8](#r8--links-between-events-vendors-and-checklists) | Links between events, vendors and checklists | ✅ Done | 4 of 4 |
| [R9](#r9--notifications-and-reminders) | Notifications and reminders | ✅ Done | 7 of 7 |
| [R10](#r10--backup-and-restore) | Backup and restore | ✅ Done | 8 of 8 |
| [R11](#r11--sharing-online-sync-and-the-team-cloud) | Sharing, online sync and the team cloud | 🚧 In progress | 38 of 50 |
| [R12](#r12--accounts-and-web-portal) | Accounts and web portal | 🚧 In progress | 22 of 25 |
| [R13](#r13--wi-fi-sync) | Wi-Fi sync | 🚧 In progress | 15 of 26 |
| [R14](#r14--privacy-and-offline-use) | Privacy and offline use | ✅ Done | 8 of 8 |
| [R15](#r15--performance-and-accessibility) | Performance and accessibility | 🚧 In progress | 0 of 4 |
| [R16](#r16--releases-and-licence) | Releases and licence | 🚧 In progress | 4 of 6 |

**Stretch requirements**

| ID | Requirement | Status | Done |
|---|---|---|---|
| [S1](#s1--custom-notification-sound) | Custom notification sound | ⬜ Not started | 0 of 1 |
| [S2](#s2--create-linked-items-in-place) | Create linked items in place | ⬜ Not started | 0 of 4 |
| [S3](#s3--search) | Search | ⬜ Not started | 0 of 3 |
| [S4](#s4--checklist-notes-with-formatting-and-photos) | Checklist notes with formatting and photos | ⬜ Not started | 0 of 3 |
| [S5](#s5--premade-checklists) | Premade checklists | ⬜ Not started | 0 of 2 |
| [S6](#s6--wedding-colours) | Wedding colours | ✅ Done | 6 of 6 |
| [S7](#s7--pdf-export-and-vendor-call-sheets) | PDF export and vendor call sheets | ⬜ Not started | 0 of 3 |
| [S8](#s8--app-store-listings) | App store listings | ⬜ Not started | 0 of 1 |
| [S9](#s9--running-late-mode) | Running-late mode | ⬜ Not started | 0 of 7 |
| [S10](#s10--vendors-in-several-weddings) | Vendors in several weddings | ⬜ Not started | 0 of 4 |
| [S11](#s11--worker-accounts-for-vendors) | Worker accounts for vendors | ⬜ Not started | 0 of 4 |
<!-- summary:end -->

## Launch day requirements (Section 2a)

### R1 | App shell and navigation

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R1.1 | Bottom bar with Schedule, Vendors, Checklists, Profile, in that order | ✅ Done | |
| R1.2 | Installs and runs on Android 9 (API 28) and later | ✅ Done | `minSdk = 28` |
| R1.3 | Adapts to foldables and large screens: no letterboxing, nothing lost on fold, unfold or rotate | 🚧 In progress | Not yet demonstrated on a Pixel Fold emulator |

### R2 | Onboarding and profile

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R2.1 | Setup form for your name, partner's name and wedding date, all required; invitees give only their name | ✅ Done | |
| R2.2 | Setup offers Restore from backup, I have an invite, and Sign in | ✅ Done | |
| R2.3 | Asks for notification permission during setup | ✅ Done | |
| R2.4 | Opens the Schedule after setup or restore, and never shows setup again | ✅ Done | |
| R2.5 | Profile edits: names, wedding date, theme (partner's name locked while paired) | ✅ Done | |
| R2.6 | About: developer, app name, version, source link, libraries and licences | ✅ Done | |
| R2.7 | Profile opens Backup & restore and Sharing | ✅ Done | |

### R3 | Events

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R3.1 | Create, edit and delete events | ✅ Done | |
| R3.2 | Title, start and end (end after start), category, reminder, location, links, notes | ✅ Done | |
| R3.3 | Change an event's category at any time | ✅ Done | |

### R4 | Day-view schedule

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R4.1 | One day, 00:00 to 23:59, scrollable | ✅ Done | |
| R4.2 | Selected date shown; any day can be opened | ✅ Done | |
| R4.3 | Strip with Categories, Filter, Go to wedding day, Go to today | ✅ Done | |
| R4.4 | Filter by category and hide checklist reminders | ✅ Done | |
| R4.5 | Floating button adds an event on the selected day | ✅ Done | |
| R4.6 | Event blocks sized by time, in the category colour, with title, emoji and times | ✅ Done | |
| R4.7 | Tap opens; long-press and drag moves in 15-minute steps, keeping its length | ✅ Done | |
| R4.8 | An event across midnight shows on both days | ✅ Done | |
| R4.9 | Sticky block for each full day of an event of 3 or more days | ✅ Done | |
| R4.10 | Overlapping events share the width in columns | ✅ Done | |
| R4.11 | Changing the wedding date asks to move, delete or leave the old date's events | ⬜ Not started | Profile saves the new date without asking |
| R4.12 | Dated checklists show on their day, at their time if they have one | ✅ Done | |

### R5 | Categories

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R5.1 | Categories panel with a back button and a scrollable list | ✅ Done | |
| R5.2 | Create, edit and delete categories: name, colour, emoji | ✅ Done | |
| R5.3 | Seven starter categories | ✅ Done | |
| R5.4 | "Other" always exists; a deleted category's events move to it | ✅ Done | |
| R5.5 | Colour and emoji changes update every block | ✅ Done | |

### R6 | Vendors

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R6.1 | Vendor card list with Add vendor | ✅ Done | |
| R6.2 | Card: name, emoji, Call, Text (if it takes texts), Navigate; tap opens the page | ✅ Done | |
| R6.3 | Create, edit and delete vendors with all their fields | ✅ Done | |
| R6.4 | Call, Text and Navigate open the dialer, messages and maps | ✅ Done | |

### R7 | Checklists

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R7.1 | Checklist list with title, "3 of 7", date and countdown | ✅ Done | |
| R7.2 | Create, edit and delete checklists: title, items, date, time, reminder, links | ✅ Done | |
| R7.3 | Countdown in days to the checklist's date | ✅ Done | |
| R7.4 | Add, edit, delete, tick and drag to reorder items | ✅ Done | |

### R8 | Links between events, vendors and checklists

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R8.1 | A link shows on both items | ✅ Done | |
| R8.2 | Each page lists its links; tapping one opens it | ✅ Done | |
| R8.3 | Removing a link from either side removes it from both | ✅ Done | |
| R8.4 | Deleting an item removes its links and nothing else | ✅ Done | |

### R9 | Notifications and reminders

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R9.1 | Notification permission asked during setup | ✅ Done | |
| R9.2 | Event reminder text: "[emoji] [title]", "Starts at [time] at [location]" | ✅ Done | |
| R9.3 | Checklist reminder: title and "[n] items left", 00:00 with no time | ✅ Done | |
| R9.4 | Tapping a notification opens the event or checklist | ✅ Done | |
| R9.5 | Reminders arrive with the app closed and after a restart | ✅ Done | Boot receiver reschedules them |
| R9.6 | Edits, moves and deletions reschedule or cancel reminders | ✅ Done | |
| R9.7 | Warns on save if the time has passed or notifications are off | ✅ Done | |

### R10 | Backup and restore

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R10.1 | Back up everything to a .zip in the documented format | ✅ Done | [docs/backup-format.md](docs/backup-format.md) |
| R10.2 | Restore during setup or any time; a failed restore changes nothing | ✅ Done | |
| R10.3 | Restores its own and older format versions, refuses newer | ✅ Done | |
| R10.4 | Says why a backup can't be restored | ✅ Done | |
| R10.5 | Encrypted by default with the 24-character recovery code; opting out needs confirming | ✅ Done | |
| R10.6 | Automatic backups to a chosen folder, daily or weekly, 5 kept | ✅ Done | |
| R10.7 | Tells the user they can share a backup file | ✅ Done | |
| R10.8 | A backup from either app restores in the other | ✅ Done | A backup from the Android app 0.5.0 restored in the iOS app, and one from the iOS app restored here, each with the other's data (checked when the iOS app's backups were built) |

### R11 | Sharing, online sync and the team cloud

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R11.1a | Roles: Partner, Day-of Coordinator, Viewer, Vendor | 🚧 In progress | Partners, coordinator and viewers work; vendors can't be invited yet |
| R11.1b | Role limits, with open invites counted | ✅ Done | |
| R11.1c | Who may invite, remove and change roles | 🚧 In progress | Coordinator's vendor powers wait on vendor invites |
| R11.1d | Viewers' and vendors' phones are view-only | ✅ Done | |
| R11.1e | Sync method chosen when the group is created, fixed for life | 🚧 In progress | Only Server-first can be chosen; Wi-Fi only says "Coming in a later update" |
| R11.1f | Any member can leave; the plan stays | ✅ Done | |
| R11.1g | Removed or signed-out devices say so and stop syncing | ✅ Done | |
| R11.1h | A lost or new device signs in and is back in the team | ✅ Done | |
| R11.2a | Join in person by scanning the invite's QR code | ⬜ Not started | No QR code is shown or scanned yet |
| R11.2b | Invite link from afar, secret after the "#" | ✅ Done | |
| R11.2c | "I have an invite" during setup | ✅ Done | |
| R11.2d | Join request with a matching 6-digit code, then approve or decline | ✅ Done | |
| R11.2e | Server-first joining goes through the server after the consent screen | ✅ Done | |
| R11.3a | Invite or link a vendor from their page; "Linked to [name]" | ⬜ Not started | |
| R11.3b | A linked vendor sees only their events and shared checklists | ⬜ Not started | |
| R11.3c | An unlinked vendor sees only the names and the date | ⬜ Not started | |
| R11.3d | Changes reach vendors at their next sync | ⬜ Not started | |
| R11.3e | "I'm a vendor" phone shows the wedding read-only and can leave | ⬜ Not started | |
| R11.4a | Online sync off until a server-first group is made, after consent | ✅ Done | |
| R11.4b | Encrypted mailboxes; checks on open, Sync now, and each minute on Sharing | ✅ Done | Background syncs on the wedding day only |
| R11.4c | No Google or Apple push services | ✅ Done | |
| R11.4d | Changes queue while offline and can sync over Wi-Fi meanwhile | ✅ Done | Changes wait in the envelope log and also travel over Wi-Fi to any member's phone |
| R11.4e | Carries all planning data, only changes, latest change wins | ✅ Done | |
| R11.4f | Sync stops 15 days after the wedding, with reminders and one 30-day extension | ⬜ Not started | The message for a partner's 30-day extension is defined, but sync doesn't stop or remind yet |
| R11.5a | Each member shares their name; "Paired with [name]" | ✅ Done | Joining asks for your name, filled in with this phone's own, and the team keeps the name typed; a later change of your own name reaches the team (checked against a local Rockgel server in an Android 11 emulator, with the iOS app) |
| R11.5b | Older installs: the first partner name becomes your own | ✅ Done | |
| R11.5c | Coordinator, viewers and vendors listed by name and role | ✅ Done | Vendors will show once they can join |
| R11.6a | End-to-end encrypted and authenticated; proof of membership first | ✅ Done | |
| R11.6b | Group secret only to partners, coordinator and viewers | ✅ Done | |
| R11.6c | Each vendor gets its own key and only its own share | ⬜ Not started | |
| R11.6d | Invite secret never reaches the server | ✅ Done | |
| R11.6e | Every change signed; changes from viewers and outsiders ignored | ✅ Done | |
| R11.6f | Removal or sign-out replaces the group secret and mailbox | ✅ Done | Vendor key replacement waits on R11.6c |
| R11.6g | The server can never add a member or a device | ✅ Done | |
| R11.7a | One team cloud per server-first group, made with the group | ✅ Done | Uploaded at the team's first sync |
| R11.7b | Partners' and coordinator's devices keep it up to date | ✅ Done | Updated after every sync that sent changes, merging on a conflict |
| R11.7c | New members, new devices and long-away phones load the plan from it | ✅ Done | Also after a new group secret, a restore, or messages that expired unread |
| R11.7d | Encrypted with a key from the group secret; re-encrypted on a new secret | ✅ Done | Uploaded for the new epoch on the new mailbox, with the backups moved there |
| R11.7e | Server keeps one backup per changed day, 3 kept | ➖ Server | See the server repository |
| R11.7f | Backup & restore lists team cloud backups; a partner can restore one | ✅ Done | Partners only, after confirming; everyone else loads the restored plan |
| R11.7g | Partners' keyrings keep earlier secrets while their backups exist | ✅ Done | Dropped once the server's 3 backups no longer need them, checked daily |
| R11.7h | Team cloud from either app opens in the other | ✅ Done | An iPhone joining a team started here loads its plan, and this phone joining an iOS team loads that plan (checked against a local Rockgel server in an Android 11 emulator, with the iOS app in the iOS 26.3 simulator) |
| R11.7i | Team cloud deleted with the group's data; devices keep their plan | ✅ Done | The server deletes it with the group mailbox; each phone keeps its plan |
| R11.8 | The Rockgel server and its API | ➖ Server | [Rockgel-Server](https://github.com/EJ6612/Rockgel-Server) |
| R11.9 | Keeping data short on the server | ➖ Server | |
| R11.10a | Hosted on Linode, Toronto, with PostgreSQL | ➖ Server | |
| R11.10b | Server source open, with Docker Compose | ➖ Server | |
| R11.10c | Privacy policy says what the server stores | ➖ Server | |
| R11.10d | App links the terms of use and privacy policy when an account is made | ✅ Done | |
| R11.11a | Choose the Rockgel server or your own | ✅ Done | |
| R11.11b | Checks HTTPS and a compatible API before saving | ✅ Done | |
| R11.11c | Consent screen names the server | ✅ Done | |
| R11.11d | A group uses one server; invites carry it | ✅ Done | |
| R11.11e | Signing in on a new device asks which server | ✅ Done | |
| R11.11f | With your own server, never contacts the Rockgel server | ✅ Done | |
| R11.12 | Sync protocol and server API documented, and followed | 🚧 In progress | [Sync protocol](https://github.com/EJ6612/Rockgel-Server/blob/main/docs/sync-protocol.md) followed for the team cloud and Wi-Fi sync; vendors still to follow |

### R12 | Accounts and web portal

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R12.1a | Partners, coordinator and vendors have accounts; viewers don't | 🚧 In progress | Vendors can't join yet |
| R12.1b | An account belongs to one server; solo and Wi-Fi-only use needs none | ✅ Done | |
| R12.1c | The team cloud belongs to the group; viewers read it with their key | ✅ Done | |
| R12.1d | One account per vendor business, kept apart from its team link | ⬜ Not started | |
| R12.2a | Username 3–30 characters; password of 10 or more not on a common list | ✅ Done | Checks the length, a list of common passwords, and that it doesn't contain the username |
| R12.2b | No email, phone number or real name | ✅ Done | |
| R12.2c | Proof of work before an account is made | ✅ Done | |
| R12.2d | Consent screen with the privacy policy and terms first | ✅ Done | |
| R12.3a | Password never leaves the device; login and unlock keys | ✅ Done | |
| R12.3b | Keyring stored encrypted on the server | ✅ Done | |
| R12.3c | 24-character recovery code shown once, with a warning | ✅ Done | |
| R12.4a | Up to 20 devices at once | ✅ Done | |
| R12.4b | Signing in on a new device brings back team, role and plan | ✅ Done | The plan and roster come from the team cloud |
| R12.4c | Each device signs with its own keys | ✅ Done | |
| R12.4d | Devices and 30 days of sign-ins listed | ✅ Done | |
| R12.4e | Sign out a device from itself, another device or the portal | ✅ Done | |
| R12.5 | "Require approval in the app" setting | ✅ Done | |
| R12.6 | Password or recovery code changes need the current one | ✅ Done | |
| R12.7a | Delete the account in the app, at once, after password and warning | ✅ Done | |
| R12.7b | Deleting removes everything the account has on the server | ✅ Done | |
| R12.7c | Leaves the team first; last partner deletes the team's data | ✅ Done | |
| R12.7d | Says what deletion can't reach | ✅ Done | |
| R12.7e | A partner can delete the team's data on the server | 🚧 In progress | On the web portal; not yet in the app |
| R12.8 | Web portal | ✅ Done | Served by the server; the Account screen opens it |
| R12.9 | Accounts and devices follow the documented API and protocol | ✅ Done | |

### R13 | Wi-Fi sync

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R13.1a | Wi-Fi-only groups never contact a server | ⬜ Not started | Wi-Fi-only groups can't be made yet |
| R13.1b | Server-first joining and removing always go through the server | ✅ Done | |
| R13.1c | Sharing screen shows the sync method, unchangeable | 🚧 In progress | Only Server-first exists so far |
| R13.1d | Asks for local network access first | ✅ Done | |
| R13.2a | Join a Wi-Fi-only group in person by QR code | ⬜ Not started | |
| R13.2b | Matching 6-digit code on both phones, 2-minute limit | ⬜ Not started | Partner pairing already compares a code |
| R13.2c | Joining finishes only once both phones save it | ⬜ Not started | |
| R13.2d | New member gets role, members and secret (or vendor key) | ⬜ Not started | |
| R13.3a | Any member can tap Sync over Wi-Fi | ✅ Done | Partners, coordinator and viewers, with no pairing; vendors come with R11.3 |
| R13.3b | Sync now offers Wi-Fi when the server can't be reached | 🚧 In progress | Sync now syncs over Wi-Fi by itself when the server can't be reached, instead of saying so and offering Sync over Wi-Fi |
| R13.3c | Looks for 60 seconds, syncs once with each phone, never on its own | ✅ Done | Ends early once every other device in the roster has synced |
| R13.3d | Shows each step with progress, and can be cancelled | ✅ Done | |
| R13.3e | Carries on in the background with a notification | ✅ Done | |
| R13.4a | Same data as online sync | ✅ Done | |
| R13.4b | Passes changes on exactly as signed | ✅ Done | Envelopes go on byte for byte, still signed by their author |
| R13.4c | A change reaches everyone however it travels, applied once | ✅ Done | Each envelope id is applied once; partners' and the coordinator's phones send Wi-Fi changes on to the server |
| R13.4d | Vendors sync only with a partner or coordinator, getting only their share | ⬜ Not started | |
| R13.4e | Server-first Wi-Fi sync stops with online sync | ⬜ Not started | Waits on R11.4f |
| R13.5a | Names and roles shared on every Wi-Fi sync | ✅ Done | Each hello carries the member's name and role, checked against the roster |
| R13.5b | Wi-Fi-only removals hand out the new secret over Wi-Fi | ⬜ Not started | |
| R13.5c | A missed group secret can arrive over Wi-Fi | ✅ Done | The phone on the newer epoch passes on the sealed rekey from the bundle |
| R13.6a | Encrypted with new keys for every connection | ✅ Done | |
| R13.6b | Proof of membership before any data | ✅ Done | Each phone signs the connection's transcript with its device key, checked against the roster |
| R13.6c | Finds phones by a tag that changes every hour | ✅ Done | |
| R13.6d | At most one connection at a time from each device | ✅ Done | |
| R13.7 | Wi-Fi sync documented in the sync protocol, and followed | 🚧 In progress | Followed for server-first teams; Wi-Fi-only groups and vendors still to come, and not yet tried with the iOS app |

### R14 | Privacy and offline use

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R14.1 | Everything but online sync works offline | ✅ Done | |
| R14.2 | Collects and sends nothing without the user's action | ✅ Done | |
| R14.3 | No third-party tracking libraries or servers | ✅ Done | |
| R14.4 | Connects only to the chosen server, and on Wi-Fi only to the group's phones | ✅ Done | |
| R14.5 | Online features off by default, behind a consent screen | ✅ Done | |
| R14.6 | Everything sent to a server encrypted on the phone | ✅ Done | |
| R14.7 | Troubleshooting email opened in the user's own email app | ✅ Done | |
| R14.8 | Backups leave the phone only when the user saves or shares them | ✅ Done | |

### R15 | Performance and accessibility

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R15.1 | Under 5% janky frames with the demo wedding plus 50 events | 🚧 In progress | Not yet measured |
| R15.2 | Main screens switch in under 1 second | 🚧 In progress | Not yet measured |
| R15.3 | Every control read aloud by TalkBack | 🚧 In progress | Not yet audited |
| R15.4 | 48×48 dp touch targets and 4.5:1 text contrast | 🚧 In progress | Not yet audited with Accessibility Scanner |

### R16 | Releases and licence

| ID | Requirement | Status | Notes |
|---|---|---|---|
| R16.1 | Each release on GitHub Releases as a signed APK | ✅ Done | [v0.5.2](https://github.com/EJ6612/ProjectRockgel/releases) is the latest |
| R16.2 | iOS releases tagged and on TestFlight | ➖ iOS | See the iOS repository |
| R16.3a | App under GPL-3.0-or-later | ✅ Done | |
| R16.3b | Server under AGPL-3.0-or-later | ➖ Server | |
| R16.3c | LICENSE starts with "Copyright (C) 2026 Elijah Dodge" | ✅ Done | |
| R16.3d | SPDX identifier in every source file | ✅ Done | |
| R16.4 | F-Droid inclusion request submitted | ⬜ Not started | |
| R16.5 | Listed on F-Droid | ⬜ Not started | |

## Stretch requirements (Section 2b)

### S1 | Custom notification sound

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S1.1 | Pick a reminder sound in Profile | ⬜ Not started | |

### S2 | Create linked items in place

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S2.1 | New vendor or checklist from the event form | ⬜ Not started | |
| S2.2 | New event or checklist from the vendor form | ⬜ Not started | |
| S2.3 | New event or vendor from the checklist form | ⬜ Not started | |
| S2.4 | The new item is saved and linked | ⬜ Not started | |

### S3 | Search

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S3.1 | Search event titles from the Schedule | ⬜ Not started | |
| S3.2 | Search checklist items from Checklists | ⬜ Not started | |
| S3.3 | Results update as you type and open the item | ⬜ Not started | |

### S4 | Checklist notes with formatting and photos

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S4.1 | Markdown notes on checklists | ⬜ Not started | |
| S4.2 | Photos in the notes | ⬜ Not started | |
| S4.3 | Notes and photos backed up and synced | ⬜ Not started | |

### S5 | Premade checklists

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S5.1 | Premade checklists offered at the end of setup | ⬜ Not started | |
| S5.2 | Accept all, choose some, or skip | ⬜ Not started | |

### S6 | Wedding colours

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S6.1a | Up to 5 wedding colours, each with an optional name | ✅ Done | |
| S6.1b | Colours are part of the plan: backed up and synced; viewers can't change them | ✅ Done | |
| S6.1c | Colours added on two devices before a sync are all kept | ✅ Done | |
| S6.2a | Tap for the accent, tap again to clear, hold to edit | ✅ Done | |
| S6.2b | The accent is each member's own setting | ✅ Done | |
| S6.2c | All colours built from the accent with 4.5:1 contrast | ✅ Done | |

### S7 | PDF export and vendor call sheets

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S7.1 | Export schedule, vendors and checklists to PDF | ⬜ Not started | |
| S7.2 | One-page call sheet for a vendor | ⬜ Not started | |
| S7.3 | New call sheets offered after running-late mode | ⬜ Not started | |

### S8 | App store listings

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S8.1 | Listed on Google Play after the closed test | ⬜ Not started | |
| S8.2 | iOS app on the App Store | ➖ iOS | |

### S9 | Running-late mode

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S9.1 | An event can follow another with a minimum gap | ⬜ Not started | |
| S9.2 | At most one event followed; loops refused | ⬜ Not started | |
| S9.3 | Starts on a later drag or edit, or "Running late" | ⬜ Not started | |
| S9.4 | Following events move down the chain, never earlier | ⬜ Not started | |
| S9.5 | Preview of every move, confirm or cancel | ⬜ Not started | |
| S9.6 | "Who to tell" list with Call and Text | ⬜ Not started | |
| S9.7 | Reminders move with their events | ⬜ Not started | |

### S10 | Vendors in several weddings

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S10.1 | A vendor phone joins several weddings | ⬜ Not started | |
| S10.2 | Weddings listed by date, each opening its schedule | ⬜ Not started | |
| S10.3 | Each wedding kept separate | ⬜ Not started | |
| S10.4 | Weddings over 7 days past move to Past | ⬜ Not started | |

### S11 | Worker accounts for vendors

| ID | Requirement | Status | Notes |
|---|---|---|---|
| S11.1 | A vendor's account adds worker accounts by invite | ⬜ Not started | |
| S11.2 | Workers see the vendor's share, read-only | ⬜ Not started | |
| S11.3 | Removing a worker cuts off their devices and replaces the vendor key | ⬜ Not started | |
| S11.4 | The couple sees the vendor once, with a worker count | ⬜ Not started | |
