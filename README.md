# Enigma — private messages over the apps you already use

Enigma is an Android app that gives you and the people you trust **your own encryption keys**, so you can send sensitive messages, photos and files over **WhatsApp, email, SMS/Messages, Signal, Telegram, a USB stick — anything** without that app, your email provider or anyone in between being able to read them.

You write the message in Enigma, and it becomes a small encrypted `.enigma` file (or a block of encrypted text) that only the people you chose can open. Send it however you like. On their phone they tap the file, choose Enigma, and read it there.

**Version 2.5.5: the owner's phone answers NFC taps again.** [Download](#download) · [Release notes](RELEASE_NOTES.md) · **[User guide](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/user-guide.html)** ([source](docs/user-guide.html)) · **[Security overview](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/security.html)** (illustrated) · [Relay design](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/relay.html) · [How the security works](#how-the-security-works)

- **Your keys, made on your phone.** Each phone makes its own keys, mixing the system's secure randomness with live camera and motion-sensor input. No account, no server, no phone number.
- **Two families of cryptography at once.** Every key agreement is X25519 **plus** ML-KEM-768 (post-quantum), and every signature is Ed25519 **plus** ML-DSA-65. An attacker would have to break both families.
- **A fresh key for every message.** Each message uses a one-time key whose private half is deleted once the message is opened, so a copy someone captured in transit can't be opened later, even with your phone (forward secrecy). Enigma's own history of messages you opened or sent is a different matter: it stays readable to whoever unlocks the phone. See [what forward secrecy covers](SECURITY.md#forward-secrecy-what-it-covers).
- **Works over any channel.** Enigma doesn't send anything itself. The messenger or email only ever carries ciphertext.
- **Chats like a messenger.** Each group has a group chat for everyone, kept apart from direct chats (one person) and small chats (people you pick). Type @ to mention someone. One thread per chat whichever way a message travels: Signal, email, any app or pasted text. Every recipient and mention is signed into the message, so a message can't be re-addressed or moved to another chat.
- **Join in person or from a distance.** Together, people join by scanning a QR code or tapping phones (NFC); keys travel over a short-lived private Wi-Fi link with an extra layer of encryption and a six-digit check code. Apart, they swap two small files over Signal (or any app), protected by a passphrase they agreed by voice; this is less secure than joining in person.
- **Two-step unlock with a self-destruct.** Passphrase or fingerprint, then a 4-digit PIN typed on Enigma's own number pad. Five wrong PINs, or a panic PIN you choose (9999 until you change it), erase Enigma's keys and data.
- **Read inside the app.** Received photos and text open inside Enigma. Nothing readable is saved to the phone unless you choose **Save to device**, which asks for your passphrase. Enigma locks whenever you leave it and blocks screenshots.

> **Status:** a development prototype that has **not been independently security-audited**. Don't rely on it for life-or-death secrets. See [SECURITY.md](SECURITY.md) for exactly what it does and doesn't protect against, and [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) for how it works.

## Screenshots

| Chats: group, direct and small | A group chat with an @mention | A direct chat |
|---|---|---|
| <img src="docs/screenshots/02-messages.png" width="240" alt="Chats list with group chats, then direct and small chats"> | <img src="docs/screenshots/03-chat.png" width="240" alt="Family group chat with sender names and an @mention"> | <img src="docs/screenshots/05-message.png" width="240" alt="Direct chat with Sam showing text, a file and a photo"> |

| Choose how it travels | Join a group in person | Second step: PIN on Enigma's own pad |
|---|---|---|
| <img src="docs/screenshots/06-send.png" width="240" alt="Send by Signal, email, another app or as text"> | <img src="docs/screenshots/09-join.png" width="240" alt="Join a group options"> | <img src="docs/screenshots/10-pin.png" width="240" alt="PIN screen with the in-app number pad"> |

*These show demo people and messages on an emulator. The messages are really encrypted, created by `ScreenshotTest`. Enigma blocks normal screenshots, so these are rendered from inside the app.*

## Download

**[Download Enigma.apk (2.5.5) from main](https://github.com/Tersy89/QuietKey/blob/main/Enigma.apk)**. Open the link and choose **Download raw**, then install the file on each phone (Android 8 or newer). Everyone in a group needs the same version.

**Your own relay server (optional):** [download enigma-relay.jar](https://github.com/Tersy89/QuietKey/blob/main/enigma-relay.jar) (**Download raw**) and follow [Run your own relay](#run-your-own-relay) below.

**Older versions:** [Enigma 1.1.0](https://github.com/Tersy89/QuietKey/raw/d123984/Enigma.apk) and others are listed in the [release notes](RELEASE_NOTES.md#older-versions).

**What this file is.** It is the project's debug-signed build, so Android may warn that the source is unknown. It is not a Play Store release and is not signed with a separate release key. There is no account. A server is optional: your own relay, if you run one. A newer `Enigma.apk` installs over an older one and keeps your data.

**Upgrading from 1.x to 2.0.** Groups, keys and history are kept, but the message format changed (ENG6): 2.0 can't open messages made by 1.x and 1.x can't open messages made by 2.0, so everyone in a group should update together. Messages sent with 1.x stay in your history (as direct chats).

**Upgrading from 0.6.0 or an early 0.7.0 test build.** Keys and group formats changed (new key types, joining and message formats), so earlier groups cannot be used. Enigma keeps your old data untouched until you choose **Start fresh**, then everyone rejoins in person.

Use disposable data while testing. There is no passphrase recovery.

## How it works, in short

1. **Set up:** choose a passphrase, a 4-digit PIN and a panic PIN, name your phone, and move the camera for five seconds.
2. **Invite:** the group owner taps **Invite new recipient → Nearby: scan or tap**; the other person taps **Join group → Nearby: scan or tap** and scans the QR code (or holds the phones together). Both screens show the same six-digit code; both confirm only if they match.
3. **Chat:** open the group chat (or **New chat** for a direct chat), type, and tap send. The first time, pick Signal, email or another app; Enigma remembers it for that chat.
4. **Receive:** tap the `.enigma` file in that app and choose **Enigma** (or **Chats → Open received**). It lands in the right chat.

The **[user guide](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/user-guide.html)** walks through every step with screenshots, covers troubleshooting, and explains the security in plain language.

## How the security works

| Layer | What it does |
|---|---|
| **Unlock** | Passphrase or fingerprint, then a 4-digit PIN that is part of the vault key. 5 wrong PINs or the panic PIN erase everything. |
| **Vault** | Identity keys, key pools, group secrets and opened history are encrypted with AES-256-GCM under the vault master key. |
| **Joining** | In person: QR code or NFC tap with matching check codes. From a distance: two files joined by a passphrase exchange (CPace) with one try; less secure than in person. Either way the invitation is owner-signed and encrypted only to the joining phone. |
| **Group secret** | A 32-byte secret shared only by members and mixed into every message key. |
| **Per-recipient message key** | A one-time key, used once and deleted: X25519 + ML-KEM-768, signed with Ed25519 + ML-DSA-65. |

If a flaw or a quantum computer breaks one cryptographic family, the other still protects the message. If a sender runs out of your one-time keys, it uses your backup key and both phones show **Reduced protection** on that message. Accepted limits (for example, someone with root access to the phone who also has your passphrase or fingerprint could try all PINs) are listed in [SECURITY.md](SECURITY.md) and [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md). The [illustrated security overview](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/security.html) has diagrams of each step, the key table and a threat-by-threat table.

## Protect and set up your device

1. Choose and repeat an app passphrase of 12–128 characters. Use **Show passphrase** to check typing; it starts hidden each time. Several random words are preferable. This cryptographically protects the local vault. There is no forgotten-passphrase recovery.
2. Choose a 4-digit PIN and a panic PIN on the number pad Enigma draws itself. The panic PIN starts as 9999 and must differ from your PIN.
3. Name the device and complete live camera setup: at least five seconds and 60 frames. No video or audio is saved. Camera and motion-sensor input are mixed into your keys alongside Android's secure random generator. Your identity keys are stored only inside the passphrase-protected vault.
4. **Device → Security & unlock** provides **Lock Enigma now**, passphrase change, **Change PIN or panic PIN**, and optional fingerprint unlock on supported Android 8+ devices with strong enrolled biometrics. Fingerprint replaces only the passphrase step; the PIN is always asked next. Changing the passphrase disables biometric unlock.

Leaving the app locks it; screen-off always locks. Camera setup, system file pickers and handing a message to another app have a controlled allowance of at most two minutes; scanning the owner's joining code allows at most five minutes and Android's Wi-Fi connection prompt 90 seconds. Coming back to Enigma ends the allowance it left under, so leaving it again locks at once. Active nearby transfers close when the app locks, closes or leaves the foreground outside those handoffs. Fresh passphrase entry is required before readable-file export, reset and security-setting changes.

## Join a group

Only the owner creates the group. On that phone open **Groups → group → Invite new recipient**. On the other phone choose **Groups → Join group**. Joining copies the group's secret, settings, member public keys and a supply of one-time keys to the new phone, encrypted so only that phone can open them. It is separate from message encryption.

### Nearby: one QR code or an NFC tap (recommended)

1. Owner: choose **Nearby: scan or tap**. Allow the permission Android asks for the first time (Nearby devices on Android 13+, Location on older phones, with Location turned on). Enigma starts its own private hotspot with no Internet and shows one code.
2. Recipient: **Join group → Nearby: scan or tap**, then tap **Scan QR code**, or hold the phones back to back with NFC on (keep both screens on until the check code appears). Tap **Connect** if Android asks to connect to the owner's device.
3. Both phones show a six-digit **check code**. Owner: tap **Codes match · Invite** only if both codes are the same. Recipient: check the code and tap **Join group**. A signed confirmation returns automatically and both screens show success.

The code works once and expires after five minutes. Only show it to the person joining. Keep both apps open; Cancel, background or screen-off stops joining. If both phones are already on the same private Wi-Fi, the owner can choose **Nearby on the same Wi-Fi** instead.

### Joining from a distance (Signal or any file transfer)

1. **Agree a passphrase** of at least four words on a call or in person, for example *orange tiger harbour nine*. Never send it in the same chat as the files, and use each passphrase once.
2. Joining person: **Groups → Join group → By Signal or file: make my request**, choose how long the request lasts (1 hour to 30 days), type the passphrase, tap **Share** and send the file to the owner (Signal, email, a USB stick, anything).
3. Owner: tap the file in Signal to open it in Enigma (or **Invite new recipient → By Signal or file: open their request**), check the name, type the passphrase and tap **Invite**, then **Share** the invitation back.
4. Joining person: tap the invitation to open it in Enigma and tap **Join**. Then send the owner a message: when it arrives, the owner sees them as **Joined**.

This is less secure than joining in person, because it relies on the passphrase. The request holds only public keys and a device name, and the invitation is encrypted so only the joining phone can open it, so Signal (or any route) is fine for both. The passphrase runs a key exchange (CPace) across the two files: the files give nothing to test a guess against, and someone who swaps a file gets one guess. The invitation opens only if both passphrases match. If it does not open, the request is cancelled: agree a new passphrase and start again, and the owner removes the old invitation in Manage members. A request works once.

Private identity keys never leave the phone. Names and self-signed keys alone do not prove a real-world identity; pair with the known person's device and compare check codes, or agree the passphrase with them by voice.

The owner repeats this for each new device, up to 30 per group. When someone joins later, the owner's signed member list travels inside messages, so existing members learn about the new person and can message them at full protection. A device identity can join multiple groups, each with an independent secret.

## Chats: send and receive

Three tabs: **Chats**, **Groups** and **Device**. Chats lists each group's **group chat** (to everyone in the group), then your **direct chats** (you and one person) and **small chats** (people you picked), newest first. One-to-one and one-to-many never mix: which chat a message belongs to comes from its signed recipient list and a signed "sent to everyone" flag.

**Send:** open a chat (or **New chat**: tap a group for everyone in it, or tick one or more people and tap **Chat with …**; **Groups → Manage members → Message** works too), type, and tap send. In a group or small chat, type **@** to mention someone. **+** attaches a file or photo, **📷** takes a photo now and attaches it; the timer button sets an expiry or **View once**. The first time, choose how it travels: **Signal**, **Email**, **Other app** or **Copy as text** (a block starting `ENG6:`). The **Send by: … ▾** button under the message box shows and changes how this chat sends, and can make it your default for all chats (also in **Device → Default way to send**). Long-press send to send once another way. Enigma stays unlocked for up to two minutes while you are in the other app, so Back brings you to the chat. If it didn't go, tap **Undo** above the message box to take it back and get your text back. Enigma can't see whether another app delivered it; only messages sent by your relay get ✓✓ delivered. The chat header shows exactly who gets what you type ("To everyone (2): Sam, Jordan"); tap it to see the list or message someone privately. Long-press a sent bubble to mark it sent, send it again another way or delete it from this phone.

**Relay server (2.1.0):** messages can travel through your own relay instead of Signal or email (see [Run your own relay](#run-your-own-relay)). Chats where everyone is on the relay send by relay automatically, replies go back the way a message came, every message says how it arrived (via relay, Signal, email), and relay messages show ✓ and ✓✓ delivered. They stay end-to-end encrypted: the relay can't read them or tell who sent them, and deletes them once collected. Enigma collects while it is open and unlocked. **Share it from your phone (2.3.0):** Device → Relay server → **Share this relay (QR)**, and the other phone scans it. **Backup relay (2.2.0):** add a second relay under Device → Relay server; if the primary doesn't take a message it goes through the backup, and if both are down Enigma offers Signal.


**Receive:** tap the `.enigma` file in Signal, your email or file manager and choose **Enigma**, or use **Chats → Open received** (a file, or pasted text). Enigma works out the group, checks the sender's signature and puts the message straight into the right chat, whichever way it came. A copy that arrives twice (say by Signal and by email) shows once. Typed text shows in the bubble; tap a photo or file to open it. **Save to device** asks for your passphrase and writes a readable copy where you choose. Nothing readable is written to storage unless you save it. A group member who was not a recipient sees "not addressed to you".

Each message is encrypted once, and the content key is wrapped separately for each recipient from their own one-time key, the sender's keys and the group secret. Files up to 50 MiB are supported; names and types are encrypted. A file that can't be read (older format, other keys, damaged) shows a plain explanation and opens nothing.

History keeps the latest 200 items and up to 150 MiB of encrypted files inside Enigma. Opened text and metadata live inside the encrypted vault; file packages stay encrypted in private storage. Original and saved files remain wherever you put them.

## Run your own relay

A relay is a small program that carries Enigma messages between phones. Run it on any computer that stays on, with Java 17 or newer. It keeps nothing on disk except its own key and access code.

**On a Mac**
1. Install Java: download **Temurin** (17 or newer, the `.pkg` for your Mac) from [adoptium.net](https://adoptium.net) and open it, or run `brew install --cask temurin`. Check in Terminal: `java -version`.
2. [Download enigma-relay.jar](https://github.com/Tersy89/QuietKey/blob/main/enigma-relay.jar) (**Download raw**). Make a folder for it, for example `enigma-relay` in your home folder, and move the jar there.
3. In Terminal:
   ```sh
   cd ~/enigma-relay
   caffeinate -i java -jar enigma-relay.jar
   ```
   `caffeinate -i` stops the Mac sleeping while the relay runs. If macOS asks whether **java** may accept incoming network connections, choose **Allow**.
4. The relay prints its join QR with the Mac's home-network address, so it works for phones on the same Wi-Fi. For phones away from home, see **Away from home** below. On each phone: **Device → Relay server → Scan the relay's QR code** (or **Change relay** if one is already set). Type `qr` to open the QR as a picture.
5. Leave the Terminal window open; closing it (or Ctrl+C) stops the relay.

**On Windows or Linux** it's the same: install Java 17 or newer, then `java -jar enigma-relay.jar` in the folder with the jar. On Windows, allow Java through the firewall for private networks.

**Every time:** start it from the same folder. It keeps its key and code in `enigma-relay-state` there; a new folder means a new relay that every phone must scan again. Keep that folder private: it holds the relay's key and its access code.

**While it runs**, type in its window: `join` shows the join QR and link again, `qr` also opens the picture, `new-code` shuts out old QRs (phones that should stay scan the new one), `status` shows waiting messages, `help` lists these. From another window, `java -jar enigma-relay.jar --show-join` prints the QR too, and the state folder has `join-qr.png`.

**Options:** `--port 8443`, `--public-host <name or address>` (when phones reach it from outside your network: a forwarded port or a server), `--hold-days 7`, `--max-memory-mb 1024`, `--state <folder>`.

**Reaching it:** phones on the same Wi-Fi work straight away. A phone on mobile data or someone else's Wi-Fi can't reach your home network's address, so the relay needs another way in.

**Away from home, with a forwarded port** (for a relay at home with a public IP address):
1. Check your connection has its own public address. In the relay computer's Terminal type `curl -4 ifconfig.me`, then compare it with the WAN or Internet address on your router's status page. If they differ, or the router's address starts with `100.64`-`100.127`, `10.`, `172.16`-`172.31` or `192.168.`, your provider shares one address between homes (common on 5G and some NBN plans) and port forwarding won't work; use a cloud server instead.
2. Find the relay computer's home-network address (the relay prints it at start-up, for example `192.168.1.50`).
3. In your router's settings (usually a web page at its own address, such as `192.168.1.1`): reserve that address for the relay computer (DHCP reservation, sometimes "static lease" or "address reservation"), then add a port forward (sometimes "virtual server" or "NAT rule"): TCP, external port 8443, to that address, internal port 8443.
4. Stop the relay (Ctrl+C) and start it again from the same folder with your public address:
   ```sh
   cd ~/enigma-relay
   caffeinate -i java -jar enigma-relay.jar --public-host 203.0.113.25
   ```
   The same folder keeps the same key and access code; only the address in the QR changes. Check the "Relay key pin" line is the same as before.
5. On each phone: **Device → Relay server → Change relay** and scan the new QR. Check it with Wi-Fi off (mobile data only): **Test connection** should say Connected. Testing on your own Wi-Fi may fail even when it works, because many routers don't loop back to their own public address.

Most home public addresses change from time to time. When yours does, restart the relay with the new address and rescan, or use a free dynamic DNS name (your router may offer one) and give that to `--public-host` instead.

What opening the port exposes: anyone on the internet can connect to port 8443, but every connection is TLS 1.3 to the relay's pinned key, sending or collecting needs the relay's access code, and messages are end-to-end encrypted so the relay can't read them. The relay does see each phone's IP address and when it connects.

**Other ways:** run the relay on a cloud server with a public address, or put the relay computer and the phones on a private network such as Tailscale and use its address with `--public-host`. A Tor route that needs neither a forwarded port nor a public address is designed but not built.

## Expiry and view once

Choose **Expiry** before encryption: no expiry (the default), five minutes, one hour, 24 hours, seven days or 30 days. It is signed into the message and checked on opening, reopening and saving. **View once** keeps no copy after the message is read. Expiry uses device clocks and cannot erase a copy someone already saved or stop a modified app from ignoring it; it is not remote self-destruction.

## Removal, panic and reset

Removing or blocking a member deletes the keys you share with them (unless they are still trusted in another group on your phone) but cannot revoke secrets already held elsewhere. For a full replacement, create a fresh group and invite the remaining members. Automatic rekeying and a second group admin are not implemented.

If you enter the panic PIN, or the wrong PIN five times, Enigma deletes its security-chip keys first, then every file, and restarts empty. Android does not let an app uninstall itself, so the empty app stays installed.

**Device → Reset app & delete local data** requires the current passphrase and the exact typed **RESET**, then clears this installation's keys, groups, setup, history/cache, permissions and URI grants and closes the app. Files outside the app remain. To start over after forgetting the passphrase, clear app data in Android Settings; this destroys the local identity and data.

## Build and test

JDK 17, SDK Platform 35, Build Tools 34.0.0, checksum-pinned Gradle 8.9 wrapper and AGP 8.7.3. This PC's SDK/tools are configured in ignored local files.

```powershell
.\tools\dev.ps1 build
.\tools\dev.ps1 protocol
.\tools\dev.ps1 devices
.\tools\dev.ps1 install -Serial YOUR_PHONE_SERIAL
.\tools\dev.ps1 device-tests -Serial YOUR_PHONE_SERIAL
```

Debug output: app/build/outputs/apk/debug/app-debug.apk; app ID app.quietkey.debug. Keep the same signing key for updates. Use the preserving device-tests helper on a phone: Gradle connected tests uninstall the app afterward.

[SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) is the living implemented design, maintained with architecture/security/workflow changes under [AGENTS.md](AGENTS.md). [TESTING.md](TESTING.md) contains phone steps; [VERIFICATION.txt](VERIFICATION.txt) records actual evidence and remaining checks.

## Licence

[MIT](LICENSE) © 2026 Tersy89. Third-party libraries (ZXing, AndroidX, Bouncy Castle) keep their own licences.
