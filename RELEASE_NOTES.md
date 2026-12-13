# Enigma release notes

Downloads for the current version are at the root of `main`: [Enigma.apk](https://github.com/Tersy89/QuietKey/blob/main/Enigma.apk) (phones) and [enigma-relay.jar](https://github.com/Tersy89/QuietKey/blob/main/enigma-relay.jar) (your own relay server). Open a link and choose **Download raw**.

Enigma is a development prototype. It has not been independently audited.

## 2.5.5 — NFC taps reach the owner's phone (14 December 2026)

- **Joining by NFC tap should work again.** Since 0.6.0 the owner's phone switched off part of its NFC while showing the code, on Android 15 and newer. On current phones that seems to have stopped it answering taps at all. It no longer does that.
- Install over 2.5.4 on both phones. Everything is kept.

## 2.5.4 — NFC tap feedback (14 December 2026)

- **The joining phone beeps when it finds the owner's phone**, and says it is reading the code. The owner's phone says when the other phone has started reading. If neither happens, the phones are not reaching each other over NFC.
- **Turn on NFC button.** Android never lets an app switch NFC on, so when it is off both screens say so and open Android's NFC switch for you.
- Install over 2.5.3 on both phones. Everything is kept.

## 2.5.3 — NFC tap joining (14 December 2026)

- **Joining by NFC tap should work again on newer phones.** While the owner's invite screen is open, Enigma now asks Android to let Enigma answer the tap. Before this, a wallet app (Google Wallet, Samsung Wallet) could keep the phone silent to taps or answer them itself, so tapping did nothing.
- If NFC is switched off on the owner's phone, the invite screen now says so instead of "NFC: ready to tap".
- Install over 2.5.2 on both phones. Everything is kept.

## 2.5.2 — nearby joining works again (13 December 2026)

- **Joining by QR code or NFC tap works again.** 2.5.1 broke it on every phone: after scanning, Android's "connect to device" prompt made Enigma lock and close the joining screen (so the NFC option disappeared with it). Enigma still locks whenever you leave it.
- Install over 2.5.1 on both phones. Everything is kept.

## 2.5.1 — locking and live-chat fixes (12 December 2026)

- **Enigma now always locks when you leave it.** After scanning a QR code, picking a file or sending through Signal, coming back used to leave a few minutes in which closing Enigma didn't lock it. Now coming back ends that, so leaving again locks at once.
- **Relay messages show up straight away.** A message that arrived while Enigma was busy (for example sending) could stay hidden until you left and reopened the chat. It now appears as soon as Enigma has finished.
- If a phone can't connect to the owner's joining hotspot, the message now also suggests **Nearby on the same Wi-Fi**.
- Install over 2.5.0. Everything is kept.

## 2.5.0 — safer joining from a distance (10 December 2026)

- **Joining by Signal or file no longer lets anyone guess the passphrase from the files.** The two files now carry a key exchange (CPace) made from your passphrase. Someone who copies them has nothing to test a guess against, and someone who swaps one gets a single guess.
- **One try.** A passphrase works for one request. If the invitation does not open, the request is cancelled: agree a new passphrase and start again.
- **You choose how long a request lasts:** 1 hour, 1 day, 7 days or 30 days.
- **The app says this method is less secure than Nearby joining**, in the Join group and Invite menus, under the passphrase box and in Device → How to use.
- Both phones need 2.5.0 for joining by file; a file from an older version is refused with a note to update. Install over 2.4.0. Everything else is kept.

## 2.4.0 — take a photo, simpler New chat (5 December 2026)

- **📷 in the chat:** take a photo with your camera and it's attached straight away. Enigma asks for the camera the first time. The plain picture is deleted once the message is encrypted (or if you remove it).
- **New chat is one simple list:** tap a group to message everyone in it, or tick one or more people and tap **Chat with …** at the bottom. People who aren't in a group with those you ticked are greyed out (a chat stays inside one group).
- Install over 2.3.x. Everything is kept.

## 2.3.1 (5 December 2026)

- The app is now called **Enigma** on your phone, instead of "Enigma (test)". Install over 2.3.0; everything is kept.

## 2.3.0 — share a relay from your phone (5 December 2026)

- Already on a relay? **Device → Relay server → Share this relay (QR)** shows its join QR on your screen. The other phone scans it (Device → Relay server → Scan the relay's QR code) and joins the same relay. Nobody needs to go to the relay computer.
- Works for the backup relay too (**Share the backup relay (QR)**).
- Anyone who scans the QR can use the relay, so show it only to people you trust. Typing `new-code` on the relay computer shuts out every copy of the old code.
- Install over 2.2.0. Everything is kept.

## 2.2.0 — backup relay (5 December 2026)

- **Device → Relay server → Backup relay:** scan a second relay's QR, ideally on a different computer or network. Enigma collects from both.
- When you send by relay, Enigma tries your primary relay first. If the primary doesn't take the message, it goes through the backup, and a short note tells you. If both are down, Enigma says **Both relays are down**, keeps the message marked not sent, and offers **Send by Signal** (or another way).
- **Make it the primary relay** swaps the two. Removing the primary makes the backup the primary.
- People you write to need to be on the backup relay too (the relay page lists who is on each). The relay program hasn't changed: use the same `enigma-relay.jar` for both.
- Install over 2.1.0. Everything is kept.

## 2.1.0 — your own relay server (5 December 2026)

Version 2's main feature: run your own server for Enigma messages. It works alongside Signal and email and doesn't replace them. You own the servers your messages pass through.

**The relay**
- Run `enigma-relay.jar` on a Mac, Windows PC or Linux computer (Java 17 or newer). It shows a **join QR**. Any phone that scans it can use the relay. There are no accounts, owners or sign-ups.
- Show the join QR again at any time: type `join` in the relay's window (`qr` also opens it as a picture), or run `java -jar enigma-relay.jar --show-join` in another window. The relay also saves `join-qr.png` and `join-link.txt` in its state folder.
- Shut out everyone with an old QR: type `new-code`. Phones that should keep using the relay scan the new QR.
- The relay finds the computer's own network address itself. Use `--public-host` for an address that phones outside your network can reach.
- Messages are held in memory only, until every recipient has collected them (7 days at most, `--hold-days`). Nothing is logged. On macOS and Linux the state folder (the relay's key and access code) is readable only by your user account.

**On the phone**
- **Device → Relay server**: scan the join QR. The screen shows **Connected** and lists the people in your groups who use the same relay (**On this relay**).
- Messages arrive by themselves while Enigma is open and unlocked. You no longer open a file from Signal or email.
- Chats where everyone is on your relay send by relay automatically (**Send by: Relay (all on relay)**). You can still pick Signal or email for any chat.
- Replies go back the way a message came.
- Every message says how it arrived: **via relay**, **via Signal**, **via email**, **via pasted text** or **via file**.
- Relay messages show **✓ relay** when the relay has them and **✓✓ delivered** when the other phone has them. If a relay message can't be sent, it's marked **not sent**; tap it to try again or send it another way.

**Security**
- Messages stay end-to-end encrypted with the same keys as before. The relay can't read them, alter them or tell who sent them.
- Phones accept only the relay whose key matches the QR (TLS 1.3 with a pinned key). Messages are padded to fixed sizes.
- The relay sees IP addresses, timing and sizes, and which mailbox gets a message. Anyone with the join QR can use the relay, so share it only with people you trust.

**Limits**
- Phones must be able to reach the relay: the same Wi‑Fi, a forwarded port, or a server with a public address.
- Messages are collected only while Enigma is open and unlocked.

**Upgrading:** install over 2.0.x. Everything is kept. Phones on 2.0.x can still exchange messages with 2.1.0 by Signal and email.

## 2.0.2 (29 November 2026)
- An **Undo** bar replaces the "Did it send?" question after sending by another app.
- **Email** opens your mail app straight to a new message with the Enigma file attached.
- The chat header shows exactly who gets your message ("To everyone (2): Sam, Jordan").

## 2.0.1 (29 November 2026)
- **Back** from Signal returns to the chat.
- New **Send by** button for each chat, and a default way to send.

## 2.0.0 — chat like a messenger (29 November 2026)
- Conversations: group chats, direct chats and small chats, with sender names and **@mentions**.
- New message format **ENG6**. 2.0 can't open messages made by 1.x, and 1.x can't open messages made by 2.0, so everyone in a group should update together. Groups, keys and history are kept.

## Older versions

- **1.1.0** (31 October 2026, the last 1.x): [download Enigma.apk 1.1.0](https://github.com/Tersy89/QuietKey/raw/d123984/Enigma.apk) · [README for 1.1.0](https://github.com/Tersy89/QuietKey/blob/d123984/README.md). Use it only with people who are also on 1.x.
- **2.3.1** (5 December 2026): [download Enigma.apk 2.3.1](https://github.com/Tersy89/QuietKey/raw/18e699e/Enigma.apk).
- **2.3.0** (5 December 2026): [download Enigma.apk 2.3.0](https://github.com/Tersy89/QuietKey/raw/c379e5b/Enigma.apk).
- **2.2.0** (5 December 2026): [download Enigma.apk 2.2.0](https://github.com/Tersy89/QuietKey/raw/ef74f33/Enigma.apk).
- **2.1.0** (5 December 2026): [download Enigma.apk 2.1.0](https://github.com/Tersy89/QuietKey/raw/6cd498f/Enigma.apk).
- **2.0.2** (29 November 2026): [download Enigma.apk 2.0.2](https://github.com/Tersy89/QuietKey/raw/ecf6357/Enigma.apk).
- Every earlier build is in the [history of Enigma.apk](https://github.com/Tersy89/QuietKey/commits/main/Enigma.apk). Per-version build and test evidence is in [VERIFICATION.txt](VERIFICATION.txt).
