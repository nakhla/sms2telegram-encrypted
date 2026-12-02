# SMS2Telegram — Encrypted Edition

A secured fork of [imTigger/SMS2Telegram](https://github.com/imTigger/SMS2Telegram),
plus a companion **Reader** app.

The original app forwards SMS to Telegram as **plain text**. Telegram bot
messages are *not* end-to-end encrypted — anyone with access to the chat, the
bot token, or Telegram's servers can read OTPs and passkeys in them.

This edition fixes that: forwarded SMS are encrypted **on the forwarder phone,
before they leave it**, and only decrypted **on your own device** in the
Reader app (or the desktop tool). Telegram only ever transports ciphertext.

```
┌────────────────┐  SMSENC1:…   ┌────────────┐  SMSENC1:…   ┌────────────────┐
│ Forwarder phone│ ───────────► │  Telegram  │ ───────────► │ Reader (you)   │
│ receives SMS   │  AES-256-GCM │  bot chat  │  copy/share/ │ decrypts with  │
│ encrypts it    │              │ (ciphertext│  getUpdates  │ the passphrase │
└────────────────┘              │  only)     │              └────────────────┘
       ▲                        └────────────┘                     │
       └──────────── /sendsms_enc (encrypted command) ◄────────────┘
                     forwarder polls, decrypts, sends the real SMS
```

## Forwarder v1.4.0 — reliability update

How the delivery queue works: every incoming SMS is appended to a
persistent outbox (a JSON list in the app's private storage; each entry
has a random ID, sender, body and queue time). A WorkManager worker
sends them oldest-first and removes an entry only after Telegram
confirms delivery. Three gaps were fixed in v1.4.0:

- **One bad message could block everything.** A permanent Telegram
  error (e.g. HTTP 400) on the oldest message stopped the whole queue;
  every retry hit the same message first. Now the failure is counted,
  the worker continues with the rest of the queue, and a message is
  dropped only after 5 permanent failures.
- **SMS received while the app was dead were lost.** Android never
  delivers SMS broadcasts to a force-stopped app, and nothing re-checked
  the phone's SMS inbox afterwards. A new catch-up scan (needs the
  READ_SMS permission) compares the system inbox against the queue and a
  delivered-message log, and queues anything missed. It runs on app
  start, on boot, from the service, and before "Retry pending messages"
  (which now also force-runs the worker instead of being swallowed by a
  scheduled backoff). First scan looks back 48 hours.
- **No safety net.** A periodic worker now drains the queue every
  15 minutes even if no trigger fired.

New options on the summary screen:

- **Start on boot** (on by default) — after a reboot or app update, a
  boot receiver runs the catch-up scan, re-arms the workers and the
  command poller, and starts the service below if enabled.
- **Keep forwarder running (service)** — a persistent foreground
  service with a status notification; the strongest "don't kill me"
  signal a normal app can send. It re-arms everything on start and is
  restarted by the OS if killed (START_STICKY). For best results also
  exempt the app from battery optimization in Android settings.

## What's in this repo

| Folder | What it is |
|---|---|
| `forwarder/` | The original SMS2Telegram app + encryption + `/sendsms` command polling |
| `reader/` | Companion Reader app (v3.1.0): TDLib login lists the bot chat in-app, Google Messages-style conversations, decrypts messages, sends `/sendsms` commands |
| `tools/smsenc.py` | Desktop reference tool: encrypt/decrypt the same format from a terminal |

## The encryption: SMSENC1

Powerful, but you only ever handle **one passphrase** — type the same one
into both apps.

```
wire text = "SMSENC1:" + Base64( version ‖ salt ‖ iv ‖ ciphertext+tag )
version   = 0x01
salt      = 16 random bytes, fresh per message
iv        = 12 random bytes, fresh per message
key       = PBKDF2-HMAC-SHA256(passphrase, salt, 210,000 iterations, 256-bit)
cipher    = AES-256-GCM, 128-bit tag, AAD = "SMSENC1"
```

- **AES-256-GCM** is authenticated: a wrong passphrase or tampered message
  fails decryption outright instead of producing garbage.
- A fresh salt + IV per message means identical SMS encrypt to completely
  different ciphertexts, and PBKDF2 makes guessing a passphrase expensive.
- The crypto code is *identical* in the forwarder, the reader, and
  `tools/smsenc.py` — a Python-generated test vector is locked in as a unit
  test in both Android apps (`SmsCryptoTest`), so the three implementations
  can't silently drift apart.
- **Passphrase strength is the whole ballgame.** Use 12+ characters,
  ideally a few random words (`correct horse battery staple` style).
  A weak passphrase can be brute-forced offline from any leaked ciphertext.

Example of what Telegram sees after this fork:

```
🔒 Encrypted SMS — decrypt with SMS2Telegram Reader
SMSENC1:AeHstwG6hrQ2HhCsrvVq7rCsAHKkbw802W+hDWN7ByQE…
```

## Setup

### 1. Create the bot (same as the original app)

Talk to [@BotFather](https://t.me/BotFather), `/newbot`, keep the token.
Open your bot, press **START**.

### 2. Forwarder phone (the one receiving SMS)

1. Build/open `forwarder/` in Android Studio, install it.
2. Step 1: enter the **Bot Token** and **Chat ID** (or *Find Chat ID*).
3. In the new **Encryption passphrase** field, enter your passphrase.
   The validation message is already sent encrypted.
4. Grant SMS permission as usual.
5. On the status screen:
   - **Encrypt forwarded SMS** — on by default once a passphrase is set.
   - **Allow remote /sendsms commands** — optional; asks for the
     *Send SMS* permission and starts the command poller.

### 3. Reader phone (your main phone)

1. Build/open `reader/` in Android Studio, install it.
2. Enter the **same** Bot Token, Chat ID, and **the same passphrase**. Save.
3. To list your forwarded SMS *inside* the Reader (the Telegram login
   feature), you need a Telegram **api_id** and **api_hash** — free, from
   Telegram itself:
   1. Go to [my.telegram.org](https://my.telegram.org) and sign in with
      your phone number (Telegram sends you a login code).
   2. Click **API development tools**.
   3. Fill in the form — App title: e.g. `SMS2Telegram Reader`,
      Short name: e.g. `sms2telegram`, Platform: **Android** — and
      click **Create application**.
   4. The page now shows your **api_id** (a number) and **api_hash**
      (a long string). Copy both.
   5. In the Reader: menu (⋮) → **Settings** → **Telegram login** —
      enter the api_id, api_hash, and your phone number, tap
      **Connect to Telegram**, then type the login code Telegram sends
      you (and your 2FA password, if you have one).
   6. Keep the api_id / api_hash private, like a password — never post
      them in public or commit them to a repo.

### 4. Reading your forwarded SMS

Tap **Refresh** — or, more reliably for bot-delivered messages, in the
Telegram app long-press a `🔒 Encrypted SMS` message → **Share → SMS2Telegram
Reader** (or copy it and use **Decrypt pasted message** in the Reader).
Decrypted messages are listed in the Reader's own inbox, newest first,
stored only on that device.

You can also decrypt on a computer:

```bash
pip install cryptography
python3 tools/smsenc.py decrypt --passphrase "your passphrase" "SMSENC1:…"
```

## Sending SMS remotely: `/sendsms`

From the **Reader app**: fill in *Phone number* and *Message text* and tap
**Send /sendsms command**. The Reader posts an **encrypted** command as the
bot into your chat:

```
/sendsms_enc SMSENC1:…
        └─ decrypts to:  SENDSMS\n+15551234567\nHello there
```

The forwarder phone polls the bot (WorkManager, every ~15 minutes — or tap
**Check for /sendsms commands now** in the forwarder app), and:

1. ignores anything not from your configured Chat ID,
2. decrypts the command with the passphrase,
3. sends the real SMS via `SmsManager`,
4. replies in the chat with an encrypted confirmation (`✅ SMS sent to …`),
   which the Reader app decrypts on Refresh.

Typing the plaintext form directly in Telegram also works, if remote
commands are enabled on the forwarder:

```
/sendsms +15551234567 Hello there
```

Prefer the encrypted form — the plaintext form exposes the number and text
to Telegram, like the original app did.

## ⚠️ One honest limitation of the Telegram Bot API

A bot **cannot read back its own outgoing messages** — `getUpdates` only
returns messages sent *to* the bot, and bots have no chat-history API.
That's why the Reader offers Share/Paste import for forwarded SMS instead
of pretending a fetch can list them, and why both apps poll `getUpdates`
**without an offset**: Telegram keeps unconfirmed updates for ~24 hours,
so the forwarder's command poller and the Reader don't consume each
other's updates; both dedupe locally by `update_id`.

If you need fully automatic reading with zero taps, the next step would be
a user-account (MTProto/TDLib) client — deliberately out of scope here,
since it requires your Telegram account credentials in the app.

## Security notes

- Telegram still sees **metadata**: that a message was sent, when, its size,
  and your bot/chat IDs. Only the content is encrypted.
- Your **bot token is powerful**: anyone with it can post as your bot and
  read commands sent to it. Keep it secret; revoke it in BotFather if lost.
- `/sendsms` is gated by: remote-commands switch **off by default**, the
  SEND_SMS permission, an exact Chat ID match, and (for the encrypted form)
  the passphrase. Processed command IDs are remembered so a re-polled
  command never sends an SMS twice.
- Passphrases and tokens are stored in each app's private
  SharedPreferences, like the original app. Anyone with unlocked physical
  access to either phone can read your SMS — use a device lock.
- Encryption happens **at delivery time** in the forwarder, so its local
  retry outbox never needs to store ciphertext keys separately — and
  Telegram never receives plaintext even on retries.

## Reader — listing the bot chat inside the app (TDLib)

The Bot API cannot return a bot's own outgoing messages — so a
Bot-API-only reader can never list forwarded SMS, and a channel
destination does not change that (bots don't receive their own channel
posts either). The Reader in `reader/` fixes this with TDLib: it logs
in as your Telegram account and reads the bot chat's history with
`GetChatHistory`. See `reader/README.md` for setup (free
`api_id`/`api_hash` from my.telegram.org, phone login code, 2FA),
the security trade-off of the third-party prebuilt TDLib AAR, and
build notes.

## Building

Both apps: open the folder in Android Studio (Gradle wrapper included) and
Run. No new third-party dependencies were added for crypto — it uses only
`javax.crypto` / `java.security` from the Android platform. (The Reader
is the exception: it bundles a prebuilt TDLib AAR — see its README.)

Unit tests (`SmsCryptoTest` in each app) verify round-trip encryption,
wrong-passphrase rejection, and the cross-language test vector shared with
`tools/smsenc.py`.

## License

MIT — see [LICENSE](LICENSE) (Copyright (c) 2026 Magdi Nakhla). The
forwarder is based on the original SMS2Telegram by Tiger-Workshop,
also MIT — see `forwarder/LICENSE.md`.
