# SMS2Telegram Reader — with Telegram login (TDLib) and SMS-style UI

## v3.1.0 — loading progress, read/unread, swipe to mark read

- **No more freeze while loading.** Decryption (PBKDF2, 210k rounds per
  message) used to run on the UI thread, one message at a time, with the
  whole inbox re-saved after each one — a long bot-chat history locked
  the app up. Decryption now runs on a background thread, the inbox is
  saved once per batch, and a **progress bar shows "Decrypting X of Y
  messages…"** so you can see exactly when loading finishes.
- **Fixed the trimmed timestamp** in the conversation list: rows could
  measure wider than the screen and push the time off the right edge.
  Rows are now full-width and the time is single-line.
- **Read/unread, Google Messages style.** New messages arrive unread:
  bold sender and preview, blue time, and a badge with the *unread*
  count. **Swipe a conversation left** to reveal "Mark as read" and
  mark it read; opening a thread also marks it read. Messages stored
  before this version count as read.

## v3.0.0 — Google Messages-style interface

- The home screen is now a **conversation list**: decrypted SMS are
  grouped by sender (parsed from the forwarder's `From:` header), each
  row showing a coloured avatar with the sender's initial, a one-line
  preview of the latest message, a Google Messages-style timestamp
  (time today, "Yesterday", weekday this week, date otherwise), and a
  badge with the message count.
- Tapping a conversation opens a **thread view** with chat bubbles
  (oldest at top, time inside each bubble). If the sender is a phone
  number, a reply box at the bottom sends an SMS back through the
  forwarder (`/sendsms_enc`, encrypted as before).
- A **search bar** filters conversations by sender or message text.
- A **Send SMS** button (bottom right) composes a message to any number.
- Everything from v2 (Bot API Refresh, Share/Paste import, TDLib login
  and bot-chat history) moved into the **Settings** screen — toolbar
  menu (⋮) → Settings. Same package, installs over v2, keeps settings
  and inbox. Android 8.0+ (minSdk 26, required by TDLib).

# SMS2Telegram Reader v2 — with Telegram login (TDLib)

Reader v1 could decrypt messages you shared/pasted into it, and its
Refresh could only fetch messages sent **to** the bot. It could never
list the forwarded SMS the bot delivered to your chat — that is a hard
limit of the Telegram Bot API (`getUpdates` returns only messages sent
to the bot, never the bot's own outgoing messages; the same holds for
channel posts, so switching the destination to a channel does not help).

Reader v2 adds the one thing that can list them: **TDLib**, Telegram's
official client library. It logs in as **your Telegram account** and
reads the bot chat's history directly.

## What changed vs v1

- Same app, same package (`com.tigerworkshop.sms2telegramreader`),
  same inbox, Share/Paste import, and `/sendsms` via the Bot API.
  Installing v2 over v1 keeps your saved settings and inbox.
- New **"Telegram login (v2)"** section: enter `api_id` / `api_hash`,
  your phone number, then the login code Telegram sends you (and your
  2FA password if you have one). Once logged in it fetches the bot
  chat's history, decrypts every `SMSENC1:` message with your
  passphrase, and lists it in the inbox. New forwarded SMS arriving
  afterwards are picked up live too.
- Version 2.0.0, minSdk 26 (Android 8.0+, required by the TDLib AAR).
  The APK is much bigger (~45 MB) because it bundles TDLib's native
  library for all four CPU architectures.

## Setup (one-time, ~2 minutes)

1. Get an `api_id` / `api_hash` — free, at
   https://my.telegram.org → **API development tools**. (Any Telegram
   account can create one; it identifies this app to Telegram.)
2. Install Reader v2. In the **Bot Token / Chat ID / passphrase**
   section, enter the same values as in v1 and tap **Save settings**.
   The bot chat is found from your bot token — no extra chat ID is
   needed for the TDLib part.
3. In **Telegram login (v2)**, enter the `api_id`, `api_hash`, and
   your Telegram phone number (with country code), then tap
   **Connect to Telegram**.
4. Enter the login code Telegram sends you (in the Telegram app or by
   SMS). If you have two-step verification, enter that password next.
5. Once it says "Logged in to Telegram", it fetches the bot chat's
   history automatically. Tap **Fetch bot chat history** any time to
   re-read it. You stay logged in — the session is stored on this
   device — until you tap **Log out of Telegram**.

## The 401 from v1, explained

`Fetch failed: Telegram API error 401` in v1 means Telegram rejected
the bot token **in the Reader** — usually a typo, a token pasted from
the wrong bot, a token that was regenerated in BotFather, or settings
saved before the token was re-typed (Refresh uses the *saved* token).
Fix it by copying the token exactly from the Forwarder (or BotFather)
into the Reader and tapping **Save settings**. Even fixed, v1 Refresh
still cannot list forwarded SMS — that is the Bot API limit above,
not a token problem. v2's Telegram login is the fix for *listing*;
the 401 fix is still needed for v1-style Refresh and for `/sendsms`.

## Security — read this before logging in

- **What logging in means:** this app signs into Telegram as you, the
  way the official app does on a new device. In principle a logged-in
  client can read your chats; this code only ever opens the chat with
  your bot (see `TdlibClient.kt` — `fetchBotHistory` / `importTdlibMessage`
  filter on that one chat id). Your login code and 2FA password are
  typed in the app and sent only to Telegram's servers.
- **Your credentials stay in the app:** `api_id` / `api_hash`, the bot
  token and the passphrase are stored in this device's private app
  storage. Never paste any of them into a chat — not even to Muse.
  Muse built this APK without ever seeing them.
- **The TDLib binary is a third-party prebuilt:** Telegram no longer
  ships a prebuilt TDLib for Android — the official route is compiling
  it from source (NDK, hours, 16+ GB RAM). This build instead uses the
  prebuilt AARs from the tdlib-android v0.1.1 GitHub release
  (`reader/app/libs/`, TDLib 1.8.64), whose SHA-256 matches the
  release's `checksums.txt` and whose four `libtdjni.so` files are
  byte-identical to the same version's AAR on Maven Central (verified
  2026-11-26). That packaging is a small community project (not
  Telegram), and its build pipeline was not independently audited
  here. If that matters to you, the alternative is building TDLib
  from source with the scripts at
  https://github.com/tdlib/td/tree/master/example/android and
  swapping the dependency — the app code against `TdApi` is the same
  either way. (Gradle could not fetch the AARs from Maven Central in
  this workspace — HTTP 403 through the egress proxy — which is why
  the verified release AARs are bundled in `app/libs/`; on a machine
  with normal Maven access, prefer the `io.github.tdlib-android`
  coordinates in `app/build.gradle.kts`.)
- **Encryption is unchanged:** messages are still `SMSENC1:`
  AES-256-GCM, decrypted on-device with your passphrase. Telegram
  still only ever transports ciphertext.

## Building

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=$HOME/android-sdk
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
gradle assembleDebug testDebugUnitTest
# APK: app/build/outputs/apk/debug/app-debug.apk
```
