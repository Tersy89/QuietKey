# Enigma 0.6.0 local setup and phone testing

Keep keys, SDK paths, device data/logs and previews local; they are ignored. Source and root APK are in the owner's private GitHub repository. VERIFICATION.txt records executed tests; SYSTEM_DESIGN.md describes the current implementation.

## This PC and build

OneDrive can lock files under app/build mid-build. If Gradle reports AccessDeniedException there, build with an init script that moves the build directory outside OneDrive, e.g. `.\gradlew.bat -I $env:LOCALAPPDATA\quietkey-build\outside-onedrive.gradle ...` containing `allprojects { layout.buildDirectory = new File(System.getenv("LOCALAPPDATA"), "quietkey-build/" + project.name) }`.

Open the editable QuietKey directory in Android Studio. Use JDK 17 under ignored .local-tools/ for Gradle; the installed Studio runtime is JDK 25 and should not run Gradle 8.9. SDK Platform 35/Build Tools 34.0.0 are installed; ignored local.properties points to this PC's SDK.

```powershell
.\tools\dev.ps1 build
.\tools\dev.ps1 protocol
.\tools\dev.ps1 devices
```

If script policy blocks the helper, use powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\dev.ps1 build. The build runs JVM tests, app/instrumentation compilation and lint. Protocol runs the original dependency-free checks and UTF-8 Java syntax parsing. On another PC install JDK 17/Android SDK, set JAVA_HOME/ANDROID_HOME and run gradlew.bat testDebugUnitTest assembleDebug lintDebug assembleDebugAndroidTest.

## Install on the phone

1. Android 8+; enable Developer options and USB debugging, connect a data cable and authorize the PC while unlocked.
2. Run .\tools\dev.ps1 devices. The serial must show device; authorize for unauthorized or check cable/drivers for an empty list.
3. Build and install with that serial:

```powershell
.\tools\dev.ps1 install -Serial YOUR_PHONE_SERIAL
.\tools\dev.ps1 device-tests -Serial YOUR_PHONE_SERIAL
```

Alternatively sign into GitHub and download root [Enigma.apk from main](https://github.com/Tersy89/QuietKey/blob/main/Enigma.apk), then open/install it. It is Enigma, app.quietkey.debug, and uses the previous debug signer. Update both pairing devices to 0.4.4. Manual installation does not run instrumentation tests.

Use disposable development data. To retain an installation, install over it and keep the signing key; uninstall/clear-data loses its keys. Do not uninstall to bypass a signing mismatch. Old data/format compatibility is not a supported release commitment.

## JVM unit tests

`gradlew testDebugUnitTest` runs the pure-Java tests, with no phone or emulator needed. `SealedProtocolTest`, `JoinProtocolTest`, `JoiningFlowTest`, `LocalJoinTest`, `JoinBootstrapTest` and `InboxTest` cover the protocol: one-time keys, multiple recipients, group binding, key pools, entropy, joining, introductions, transport frames and labels. Since 2.0.0 they also cover the signed everyone flag and mentions (only recipients can be mentioned, tampering fails), refusal of ENG5 packages with an update hint, group/direct/small conversation threading independent of route (including 1.x records), and mention display and encoding. `SealedProtocolTest` also checks that damaging either the X25519 or the ML-KEM half of a key stops decryption, and that a signature needs both its Ed25519 and ML-DSA halves. It also checks that removing or blocking a member deletes the keys shared with them unless they are still in another group, and that the owner reserve is kept. `PinBoxTest` covers the PIN key, panic PIN and stored attempt count. `CPaceTest` (2.5.0) checks the CPace code against the test vectors in draft-irtf-cfrg-cpace-21, appendix B.1: length prefixes, the generator, both public values, the shared point, the session key and the low-order points that must be refused. `JoinPhraseTest` (rewritten in 2.5.0) covers remote joining by file: a full exchange, a wrong passphrase on either side, a swapped request, an intercepted invitation without the joiner's kept state, changed files, an invitation for another request (refused without using up the try), old EJP1 files, one request per passphrase, and the four request lifetimes.

`PinLockTest` (instrumentation, opt-in `enigmaUiTest=true`, disposable emulator only) checks wrong-PIN counting, the wipe after the fifth wrong PIN and the panic-PIN wipe. Wiping deletes every Keystore key of the app; never run it on a phone.

## 2.5.5 - NFC without the owner's polling switch

1. NFC on both, both screens on and unlocked, cases off. Hold the phones back to back: the joiner beeps, says it found the owner's phone, the owner says the other phone touched it, and the check code appears. Swap roles and repeat.
2. Neither phone shows Android's tag screen and neither locks during the tap.
3. If still silent: on the joiner's Join nearby screen, touch a contactless bank or transit card to its back. A beep means the joiner's reader works and the owner's phone is not answering.

## 2.5.4 - NFC tap feedback

1. With NFC off on either phone, its nearby screen says NFC is off and shows Turn on NFC; the button opens Android's NFC switch, and the line changes to ready once it is on (also when switched from the quick settings shade). Enigma is still unlocked on return.
2. NFC on both: hold the phones back to back. Record which of these happen: the joiner beeps; the joiner says "Found the owner's phone"; the owner says "the other phone touched this one"; the joiner shows the check code.

## 2.5.3 - NFC tap joining

1. Both phones: NFC on (Android settings → Connected devices / Connections → NFC). Owner: Invite new recipient → Nearby: scan or tap. The screen shows "NFC: ready to tap". With NFC off it says NFC is off instead.
2. Joiner: Join group → Nearby: scan or tap. Do not tap Scan QR code. Hold the phones back to back, both screens on and unlocked, for two or three seconds. The joiner shows the check code, Android asks to connect to the owner's device, and joining completes.
3. Repeat with a wallet app (Google Wallet or Samsung Wallet) set as the default payment app on the owner's phone.
4. After joining or Cancel, a contactless payment still works on the owner's phone (Enigma has let go of the tap).

## 2.5.2 - nearby joining after the 2.5.1 regression

1. Owner: Invite new recipient → Nearby: scan or tap. The screen shows the QR and "NFC: ready to tap".
2. Joiner: Join group → Nearby: scan or tap → Scan QR code. Android asks to connect to the owner's device: allow it. Enigma stays unlocked, both phones show the same check code, and joining completes.
3. Repeat with an NFC tap instead of the scanner.
4. Then press Home on the joiner: reopening Enigma asks to unlock.

## 2.5.1 - locking and live chats

1. Unlock Enigma. Device → Relay server → Scan the relay's QR code, then press Back in the scanner. Back in Enigma, press Home (or swipe it away): reopening asks to unlock.
2. Same after sending a message through Signal and coming back: leave Enigma again and it is locked.
3. Two phones on the same relay, both in the same chat. Send from each phone several times, including while the other is sending: every message appears on the other phone without leaving the chat.
4. Nearby joining where the joiner can't reach the owner's hotspot: the message suggests Nearby on the same Wi-Fi. On the same Wi-Fi, the owner chooses Nearby on the same Wi-Fi and the joiner Nearby: scan or tap; joining completes.

## Relay away from home with a forwarded port (11 December 2026)

1. Start the relay with no --public-host: it prints the home-network address, "Only phones on the same Wi-Fi can use this join link" and the port-forward hint naming the port and that address.
2. Check the connection is not behind CGNAT (`curl -4 ifconfig.me` matches the router's WAN address). Reserve the relay computer's address on the router and forward TCP 8443 to it.
3. Restart the relay from the same folder with `--public-host <public address>`. The key pin printed is the same as before; only the address in the link changes.
4. On a phone with Wi-Fi off (mobile data only): Device → Relay server → Change relay, scan the new QR. Test connection says Connected.
5. Send a message between two phones that are both away from home: it arrives by itself and shows ✓✓.
6. Stop the relay: Test connection fails with a plain message, and sending offers another way.

## 2.5.0 - joining from a distance with CPace

Both phones need 2.5.0. Two phones, not together (or pretend): agree a passphrase by voice.

1. Joiner: Groups → Join group. Under both By Signal or file buttons it says "Less secure than Nearby." Tap **By Signal or file: make my request**; choose how long (7 days is highlighted); type the passphrase. Under the box: "Less secure than Nearby joining, because it relies on the passphrase. See SECURITY.md". Share the file in Signal.
2. Owner: tap the file in Signal; choose the group if asked; check the name and fingerprint; type the passphrase → Invite → Share the invitation back.
3. Joiner: tap the invitation → Join → send the owner a message; the owner shows them as Joined.
4. One try, joiner side: repeat 1 and 2 with the owner typing a different passphrase. The joiner's phone says the invitation did not open and that the request is cancelled; opening the same file again says no request is waiting. The owner removes the Invited entry in Manage members.
5. One try, owner side: make a second request with the same passphrase as an earlier one. The owner's phone refuses it ("already used for another request").
6. A request file from 2.4.0 or older: refused with a note to update.
7. Choose 1 hour, wait past it, and check the owner's phone refuses the request as expired.
8. Device → How to use → "5. Joining from a distance" describes the steps above and says it is less secure than Nearby.

## 2.4.0 - take a photo, simpler New chat

1. In a chat, tap 📷. Allow the camera the first time. The camera app opens; take a picture and confirm. Back in Enigma the draft shows "📎 Photo <date time>.jpg"; send it and the other phone sees the photo.
2. Take a photo, then Remove it from the draft; take another and switch to a different chat: nothing is sent.
3. Deny the camera permission: Enigma says it needs the camera and + still works.
4. Chats → New chat: groups at the top (tap one: its group chat opens); people below with the groups they're in. Tick one person: the button reads "Chat with <name>"; tick a second: "Chat with <name>, <name>". Someone who shares no group with your ticks is greyed out and says so when tapped.

## 2.3.0 - share a relay from a phone

1. On a phone that shows Connected: Device → Relay server → Share this relay (QR). The QR, the relay's address and the warning appear.
2. On the other phone: Device → Relay server → Scan the relay's QR code, scan it. It shows Connected, and after a moment each phone lists the other under "On this relay".
3. With a backup relay set, Share the backup relay (QR) works the same way into the other phone's Backup relay.

## 2.2.0 - backup relay

1. Run two relays (for example the PC and the Mac). On both phones: Device → Relay server → scan the first QR, then under BACKUP RELAY scan the second. Both sections show Connected and each other under "On this relay".
2. Stop the primary relay. Send: the bubble shows "✓ relay", a toast says it went through the backup relay, and it arrives on the other phone (✓✓ delivered).
3. Stop both relays. Send: "Both relays are down" lists each relay; Send by Signal opens Signal with the file. Later leaves the bubble "relay · not sent, tap to retry"; start a relay and tap it → Try the relay again sends it.
4. Make it the primary relay swaps the two; Remove relay on the primary makes the backup the primary.

## Relay on a Mac (enigma-relay.jar from main)

1. Install Java 17 or newer (Temurin from adoptium.net, or `brew install --cask temurin`); `java -version` works in Terminal.
2. Download enigma-relay.jar from main (Download raw) into its own folder; in Terminal `cd` there and run `caffeinate -i java -jar enigma-relay.jar`. Allow java to accept incoming connections if asked.
3. The join QR draws as a square of blocks; the link under it shows the Mac's Wi-Fi address (check with `ipconfig getifaddr en0`). `ls -ld enigma-relay-state` shows `drwx------`.
4. Type `qr`: Preview opens the QR. Type `status`, `join`, `help`. In a second Terminal window in the same folder, `java -jar enigma-relay.jar --show-join` prints the same link.
5. On each phone: Device → Relay server → Change relay → scan. Both show Connected and each other under ON THIS RELAY; a message shows ✓✓ delivered.
6. Ctrl+C, start again from the same folder: same link; phones reconnect without scanning.

## 2.1.0 - relay messages (stage R2)

1. Update the relay program on the PC (the new `enigma-relay.jar`; same state folder, so the join link stays the same) and start it.
2. On both phones: Device → Relay server → scan the join QR (or Change relay). Each shows "Connected: collecting your messages", and after a moment the other phone's name appears under ON THIS RELAY.
3. In a chat with only those two, the button reads "Send by: Relay (all on relay)". Send: the bubble shows "✓ relay", then "✓✓ delivered" when the other phone has it. The other phone shows it without opening any file, tagged "via relay".
4. Reply from the other phone: it goes by relay automatically.
5. Stop the relay and send: the bubble says not sent; tap it, choose Send another way, and Signal still works. Start the relay again: Try the relay again sends it.
6. Send a message by Signal and open it on the other phone from Signal: it shows "via Signal", and that chat's button says "(how they wrote)" if not everyone is on the relay.
7. Lock one phone, send to it, unlock it: the message arrives within a few seconds of unlocking (nothing is collected while locked).
8. A phone not on the relay in a group chat: the button does not pick Relay; choosing Relay anyway leaves it waiting on the relay until that phone joins (up to the hold time).

## 2.0.2 - fixes from the second test

1. Send by Signal and send it; come back: no question, the bubble shows "↗ Signal" and an Undo bar sits above the message box. ✕ hides it.
2. Send by Signal, press Back in Signal without sending: tap Undo; the message is gone and its text is back.
3. Send by Email with Gmail (or another mail app) signed in: the mail app opens straight to a new email with the .enigma file attached and subject "Enigma message".
4. In a group chat the header reads "To everyone (N): names"; tap it for Who gets these. In a direct chat it reads "Direct · only name".
5. Relay: with the Windows Firewall rule fixed, Device → Relay server → Test connection says "Relay reached".

## 2.0.1 - fixes from the first test

1. Send by Signal, then press Back in Signal without choosing a chat. Enigma is still unlocked and shows the chat, then asks "Did it send?". Choose No: the message is gone and its text is back in the composer.
2. Send by Signal and send it for real. On return choose Yes: the bubble shows "↗ Signal" without "not confirmed". Choose Not sure on another: it shows "not confirmed"; tapping it asks again.
3. Stay in Signal more than two minutes, or turn the screen off: Enigma is locked on return.
4. Send by button under the composer: change the route; tick "Make it my default for all chats"; another chat shows "(default)". Device → Default way to send → Ask each time: chats without their own choice ask again.
5. Long-press a sent bubble: It was sent, Send again another way, Delete from this phone.
6. Device → Relay server → Scan the relay's QR code (relay running on a computer on the same Wi-Fi). Test connection says "Relay reached". With the relay stopped, it says it couldn't reach the address. If Windows Firewall blocks Java, it fails the same way.

## Chat 2.0 - priority phone checks

Install 2.0.0 on every phone in the test group first (1.x and 2.0 can't open each other's messages).

1. Group chat: in a three-person group, send in the group chat by Signal. Both others open it: it appears in their group chat with the sender's name, not in a direct chat.
2. Direct chat: Groups → Manage members → Message → send to one person. Only that person can open it; the third gets "not addressed to you". It appears in the direct chat on both phones.
3. Small chat: New chat → tick two people → send. It appears in a "Name, Name" chat on all three phones.
4. Mentions: in the group chat type @, pick a person, send. That person's phone highlights "@You" and the bubble border, and says they were mentioned; the third phone shows "@Name" with its own name for that person.
5. Routes: send once each by Signal, Email, Other app and Copy as text. "Remember for this chat" sets the route shown under the composer; long-press send changes it. With Signal not installed, Signal is not offered.
6. Same message twice: long-press a sent bubble → send again by email. The receiver opens the Signal copy and the email copy; the message shows once and the second says "Already received".
7. Old format: open a message made by a 1.x phone. It is refused with "made by an older Enigma (before 2.0)" and nothing opens.
8. Back button: leaves a chat for Chats; a photo returns to its chat.

## Relay program (stage R1)

`.\tools\dev.ps1 build` also runs `:relay:test` and builds `enigma-relay.jar` under the build folder (`relay/libs/`). `RelayCoreTest` covers relay decisions without sockets. `RelayServerTest` runs the relay over real pinned TLS 1.3 on 127.0.0.1 with `RelayClient` acting as the phones.

To try the relay by hand (with JDK 17 on the path):

```powershell
java -jar $env:LOCALAPPDATA\quietkey-build\relay\libs\enigma-relay.jar --port 18443 --bind 127.0.0.1 --state $env:TEMP\enigma-relay-test
```

It prints its key pin, a setup link and a QR code. Keep the state folder out of the repository: it holds the relay's private TLS key. The app cannot use a relay until stage R2, so there are no phone checks yet. Remaining manual checks for R1: run the jar on a Raspberry Pi (64-bit Raspberry Pi OS with OpenJDK 17) and on Linux, and scan the printed QR from a phone camera app.

## 1.0.0 - owner phone results (30 October 2026) and remaining checks

Run by the owner on two physical phones with the versionCode 12 build: joining between the two phones, sending a JPEG, opening an older .enigma file made by the same phone under different keys (refused), and the panic PIN (erased Enigma). Not run by the owner: fingerprint + PIN. The 1.0.0 build changes only the PIN entry (in-app number pad) and the error text for unreadable files; it still needs a quick phone check that the number pad types into the PIN, repeat PIN and panic PIN fields and that the phone keyboard no longer appears for them.

## 0.7.0 - priority phone checks

1. Install over 0.6.0 (or the earlier 0.7.0 test APK). After the passphrase, the app asks for a new PIN and panic PIN; then it shows "New keys needed" and keeps the old data. Start fresh asks for the passphrase and confirmation, then runs camera setup.
1a. Lock and unlock: passphrase, then PIN. Enable biometric unlock again (setting the PIN turned it off); then fingerprint, then PIN. A wrong PIN shows the attempts left; a correct PIN resets the count.
1b. On a phone whose Enigma data you do not need: five wrong PINs erase Enigma, and so does the panic PIN. The app should restart at "Protect Enigma".
2. Join a second phone nearby (QR and NFC; both phones should show matching check codes) and from a distance by Signal with a passphrase.
3. Send a message from each phone to the other. Neither should say "Reduced protection". Opening the same .enigma file a second time shows the stored copy.
4. Join a third phone. After the owner sends any message to the second phone, the second and third phones message each other without "Reduced protection".
5. Send one message to two people. Both open it; a third member gets "not addressed to you".
6. View once: the message opens once and is not listed as openable afterwards.
7. Send as text: paste the ENG6: text into a chat and open it with Chats → Open received, then Open pasted text.

## Automated Android checks

The device-tests helper installs with adb install -r and runs instrumentation directly. Default Keystore signing/OAEP/file/vault tests use isolated file contexts and preserve the user's stored vault. Password-vault, UI, QR and biometric tests are explicitly skipped unless running the opted-in generic disposable emulator.

Do not run Gradle connectedDebugAndroidTest on a retained phone installation: it uninstalls the target afterward. Use it only on an identified disposable emulator with a fresh app installation:

```powershell
.\gradlew.bat connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.enigmaUiTest=true'
```

EnigmaUiTest was removed in 0.7.0. It still drove screens removed in 0.5.0 and had not run since; ScreenshotTest is the current emulator walkthrough. The removed UI test covers password creation/unlock, live emulated-camera setup, tabs, explicit recipients on Messages → Send, Send as text instead with TTL, pasted-text opening and external replay rejection, reopening from a conversation, background/manual lock clearing the draft, a 200,000-byte file sent as .enigma through Android's actual picker, saved for USB from the conversation, reopened through Receive → Open .enigma file and restored with fresh authentication, guide/reset cancellation and FLAG_SECURE. Sharing opens Android's share sheet, which locks Enigma; the test dismisses it and unlocks again. InboxTest (JVM) covers conversation grouping/order, labels, preview limits and a typed message round-tripping as a .enigma file. JoiningFlowTest, JoinBootstrapTest, LocalJoinTest and PairingProtocolTest cover joining; QrImageTest covers the single joining QR.

The password-vault test checks device-bound encryption, wrong password/key/corrupt vault/envelope failures, closed-session key clearing and password replacement without changing stored groups. It is emulator-only because changing password protection disables the app's shared biometric alias.

## Opt-in emulator fingerprint regression

Use only the disposable generic EnigmaTest emulator. The multi-frame QR camera regressions (QrScanTest) were removed with multi-frame QR joining in 0.5.0.

1. For fingerprint testing, enroll fingerprint 1 with an emulator screen PIN in Android Settings. Keep the disposable vault from setupCameraAndNavigation (password Emulator passphrase 04). Run EnigmaUiTest#biometricEnableCancelAndUnlock with enigmaBiometricTest=true. Release any held emulator finger before starting. At BIO_ENABLE_READY and BIO_UNLOCK_READY, issue adb -s emulator-5554 emu finger remove, then emu finger touch 1 within 25 seconds; a held finger does not create a new authentication event. Missing host input deliberately fails the test. The test verifies passphrase-confirmed enable, cancellation without vault access, authenticated unlock and passphrase-confirmed disable. The retry waits for the real unlock button to become accessible after the cancelled system prompt closes.

These methods are skipped by the preserving phone helper. Run the full first-use UI test only after intentionally clearing the identified disposable emulator's app data. Do not clear or uninstall a retained phone to prepare tests.

## Password and one-phone checks

- First use: choose/repeat at least 12 characters; toggle Show passphrase to check typing and hide it again, name device, complete five-second/60-frame camera setup. Deny/cancel camera and retry. Restart: require password before any group/history is visible; fingerprint remains stable.
- Wrong password refuses access and delays retries; correct password unlocks. Background and screen-off lock the app and clear plaintext/drafts. Camera-setup/file-picker handoffs continue for at most two minutes; QR scanning allows at most five minutes; longer waits must require unlock and cancel stale results.
- Change password using the current password. Old password must fail; new password preserves keys/groups/history and disables biometric unlock. In Device → Security & unlock, on a supported strong enrolled device enable biometric unlock using fresh password; verify cancel/failure does not unlock. Change enrollment and confirm password remains available.
- Messages → Send initially has no selected recipient. Encrypt & share and Send as text instead stay disabled until another approved member is explicitly selected, including after switching groups. Missing/self/unknown recipients must not create output.
- Send Unicode text, paste/decrypt the complete QKD3 packet. External replay fails; explicit local history reopening succeeds before expiry. Tampering fails without plaintext. TTL defaults to No expiry; exercise expiring text/files and expiry while the Save picker is open.
- Encrypt/restore images, PDFs and arbitrary binary files; compare bytes/hash and preserve sources. Test empty, 50 MiB boundary,oversized,truncated/tampered packages. Readable export requires the current app password even after biometric unlock; saved readable copies remain outside the vault.
- Inspect tabs, group/member names/fingerprints, history after restart, screenshot blocking, airplane mode, larger font/display and keyboard accessibility. No network connection is required for cryptography.

## Receiving fix — priority phone check

1. On both phones keep the Starter group. Join a new group, then on the receiving phone select **Starter group** before pasting a message encrypted in the new group. It must decrypt and switch to the new group.
2. Send a long message through a messenger that wraps text (or paste it with added line breaks). It must still decrypt.
3. Paste a message for a group not on this phone: the error must say to join that group first.

## Nearby joining — priority phone checks

Update both phones to 0.5.0 (installs over 0.4.4; same debug signer). Owner creates a group and taps Invite new recipient. Recipient taps Groups → Join group.

1. **QR, hotspot (S23 owner → P30 recipient, then reversed):** owner chooses Nearby: QR code or NFC tap and allows Nearby devices (13+) or Location (P30; Location must be on). Check the hotspot starts without opening Settings and one QR appears. Recipient chooses Scan or tap → Scan owner's code, then Connect in Android's prompt. Both screens must show the same six-digit check code; owner taps Codes match · Invite, recipient Join group. Both show success; owner shows Joined. Note whether the owner's normal Wi-Fi drops and returns.
2. **NFC (fixed in 0.6.0; 0.5.0 showed Android's "Empty tag"):** repeat with NFC on both phones, holding them back to back instead of scanning, until the check code appears. Repeat once after first opening and backing out of Scan QR code on the recipient. Neither phone may show Android's tag screen or lock Enigma. Note each phone's Android version (owner polling suppression needs Android 15+).
3. **Same Wi-Fi:** both on the home Wi-Fi; owner chooses Nearby on the same Wi-Fi.
4. **Messaging after joining:** send A→B and B→A text and a file in the new group; both must decrypt.
5. **Negative cases:** scan an expired code (wait five minutes), Cancel on either phone mid-join, owner Decline, recipient Decline, deny the permission, deny Android's Connect prompt, move out of range, background/screen-off during joining. None may save a group without confirmation; the hotspot must stop afterwards.
6. **Check-code race (optional):** with a third phone, scan the owner's QR first. The owner's check code must differ from the intended recipient's screen; Decline.

## Messages 0.6.0 — priority phone checks

1. Messages → Send: type a message, choose group and person, Encrypt & share → WhatsApp (or any app). On the other phone tap the received .enigma file → open with Enigma → unlock: the text shows in Enigma, from the right person and group.
2. Send a photo the same way. It must open as a picture inside Enigma, not save to the phone. Save to device asks for the passphrase and saves where you choose.
3. Send a PDF or other file: Enigma shows name/size and offers Save to device only.
4. Messages → Receive → Open .enigma file from Downloads/Files works the same. Send as text instead → paste on the other phone → Receive → Open pasted text.
5. Conversations: each person/group appears once on Messages, newest first; inside, sent items are on the right, received on the left; tapping reopens; sent items offer Share again and Save .enigma file (for USB).
6. Expiry: send with 5 minutes; an open message closes when it expires and can no longer be opened.
7. Background while a photo is open: Enigma locks and the photo is gone after unlock.

## Joining from a distance — phone checks

1. Agree a four-word passphrase by voice. Recipient: Join group → By Signal or file: make my request → passphrase → Share → Signal to the owner.
2. Owner: tap the file in Signal; Enigma opens (unlock first), asks which group if it owns several, then the passphrase; Invite → Share → Signal back.
3. Recipient: tap the invitation in Signal → Join. Send the owner a message; the owner's Manage members shows the recipient as Joined.
4. Repeat with Save file and a USB copy instead of Signal, and with the owner using Invite new recipient → By Signal or file: open their request.
5. Negative: a short phrase (refused before anything is made), a wrong phrase on either side, a request file opened on a phone that owns no group, an invitation opened on a phone with no waiting request, the same request opened twice for two groups, a modified file. All must be refused with a plain message.

## README screenshots

MessageRecordTest (instrumentation, runs by default and touches no vault or keys) checks that a history record saved by 1.1.0 still reads after the 2.0.0 upgrade (and counts as sent), and that the 2.0.0 fields and the 2.0.1 "not confirmed" state survive saving.

RelayLinkTest (JVM) checks the relay setting: the setup link the relay prints is parsed strictly (damaged prefix, port, pin, code, host or duplicate fields refused; a blank host needs an address), and Test connection reaches the real relay program over pinned TLS 1.3 on localhost, refuses a wrong access code or a relay whose key does not match, and reports an unreachable address plainly. 2.1.0: a padded package reaches only the addressed mailbox (the app and the relay derive the same mailbox ID), padding sizes and damaged padding.

RelayEndToEndTest (JVM, 2.1.0) sends a real ENG6 message from one member to two others through the real relay program and checks each opens it, an outsider's mailbox stays empty, and the relay deletes it once both have collected; relay notes travel as ordinary packages, parse strictly, and pad to the same size as a short message. The relay module's own tests (RelayCoreTest, RelayServerTest, RelayMainTest; 16, one of which runs only on macOS/Linux) cover admission by access code, mailbox signatures, ownership, retention, quotas, long polling, code rotation, reading an R1 state, and showing the join link on demand (the saved join-qr.png scans back to the link; typed join, status and new-code; a new code survives a restart; the state folder is owner-only on POSIX systems).

ScreenshotTest (2.5.0) also drives joining by file on the emulator: make a request (lifetime choice, the less-secure note, Request ready), open an invitation made with a different passphrase (the request is cancelled and the right invitation then finds no request waiting), make a second request and join a demo owner's group with the right passphrase, then act as owner for a demo request (group choice, passphrase, Invitation ready) and check the same passphrase is refused for a second demo request. The demo phones are test-side identities; no second device is involved. ScreenshotTest (2.4.0) also checks the 📷 button, attaches a photo file the way the camera result does and checks Remove deletes the plain file, and drives New chat: tick Sam, tick Jordan, the button names both, and it opens their small chat.

RelayLinkTest also checks (2.3.0) that the QR a phone shows to share its relay scans back to the same address, key pin and access code at two sizes.

RelayChoiceTest (JVM, 2.2.0) covers remembering several relays per member (newest first, no duplicates, capped, 2.1.0 single-pin entries) and the order a message tries the relays (primary first; the relay everyone is on first; no relay set).

RelayFlowTest (instrumentation, opt-in with -e enigmaRelay "<join link with host 10.0.2.2>", fresh disposable emulator, relay program running on the PC) seeds a phone with a group shared with "Sam" and plays Sam with Sam's own keys: the phone must announce itself, receive Sam's message by itself tagged "via relay", pick Relay for the reply automatically, deliver it, and show ✓✓ after Sam's receipt. Its second test (2.2.0, run on another fresh installation) sets a primary relay that is down (port 9, its own key) and the real relay as the backup: Sam says he is on both, the reply must go through the backup ("✓ relay", Sam opens it), and with the backup also down the phone shows "Both relays are down" with another way offered and the bubble stays "not sent".

docs/screenshots comes from ScreenshotTest. It is opt-in and emulator-only, and needs a fresh installation. It seeds demo members (Sam, Jordan) and genuinely encrypted demo messages, then renders the real screens from inside the app, because FLAG_SECURE blocks screen capture. Run it on a disposable emulator only:

```powershell
adb install -r app-debug.apk; adb install -r app-debug-androidTest.apk
adb shell am instrument -w -e class app.quietkey.ScreenshotTest -e enigmaScreenshots true app.quietkey.debug.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/app.quietkey.debug/files/screenshots/. docs/screenshots/
```

## Destructive reset — disposable installation only

Device → Reset app & delete local data: require current passphrase, then exact RESET. Empty/wrong confirmation or Cancel preserves data. Valid reset closes the app and deletes its local keys/groups/history/setup/cache, revokes permissions and creates a different fingerprint on next setup. External original/exported/shared files remain. Forgotten-password reset is Android Settings → Apps → Enigma → Storage → Clear data.

The emulator-only full-reset harness takes enigmaUiTest=true plus enigmaResetTest=true. Reset intentionally kills instrumentation; a subsequent Keystore test with recorded beforeIdentity checks a new identity. It is never part of the normal phone helper.

Physical-phone nearby joining (hotspot, Wi-Fi prompt, NFC, single-QR scanning), vendor biometric prompts/invalidation, vendor camera/Keystore behavior, phone-update retention and accessibility remain manual checks unless separately recorded in VERIFICATION.txt. These tests are not an independent security audit.
