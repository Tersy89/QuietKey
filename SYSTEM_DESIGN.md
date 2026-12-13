# Enigma system design

Version: 2.5.5 (versionCode 28), a development prototype release. Updated: 14 December 2026.

This is the living description of the implemented system. Update it with the code whenever its architecture, workflows, security or limitations change. Test evidence belongs in VERIFICATION.txt; threat details belong in SECURITY.md. Planned work is listed separately at the end. Earlier versions (0.3 to 0.6.0) used RSA identities, QKD3/file-v3 packets and QKJ1/QKG2/QKA1 joining; those were removed in 0.7.0 and are described only in the change log.

## Purpose and trust model

Enigma encrypts offline text and arbitrary files for selected members of an owner-managed group. An external messenger, or since 2.1.0 a relay server the owner runs, carries the encrypted packets. Enigma has no account service, central delivery backend or VPN. It holds Android's INTERNET permission for a temporary local joining socket over an app-started local-only hotspot or shared Wi-Fi, and (2.1.0) to send and collect messages through the relay saved in Device settings. Without a relay, messages never use the network.

Every installation has a hybrid device identity. Each group has an independent 32-byte secret. A device identity can participate in several groups. A message needs a recipient's one-time private keys (X25519 and ML-KEM-768) **and** the group secret to be read, and the sender's Ed25519 and ML-DSA-65 signatures to be accepted. The owner authenticates the member roster; trusting the owner delegates member introduction, not access to every recipient's private content. Names are owner-provided labels, not verified real-world identities. First pairing is performed directly between the owner's and joiner's phones.

Goals that must be kept: key generation uses OS randomness with live camera and motion input mixed in; only group members can decrypt a group's messages; every message is signed by its sender; only the selected recipients can read it; identity keys are exchanged only in person (nearby QR/NFC or manual file), never through a server or key directory. Non-goal: compatibility with OpenPGP or GnuPG.

## Components

| Component | Responsibility |
|---|---|
| MainActivity | Three-tab UI (Messages, Groups, Device), lock/PIN screens and the in-app number pad, guided joining, conversations, send/receive, in-memory viewer, external open/share workflows |
| Identity | Hybrid identity: Ed25519 + ML-DSA-65 signing keys, X25519 agreement key; `sign` makes both signatures, `verify` needs both |
| PostQuantum | ML-KEM-768 and ML-DSA-65 helpers over Bouncy Castle 1.86 (key seeds from Entropy) |
| PreKey / KeyPools | Backup and one-time keys (X25519 + ML-KEM-768, Ed25519-signed), per-contact pools, owner reserve, refill, deletion of removed people's keys |
| Entropy | Key-generation randomness: SecureRandom plus camera digests and motion-sensor readings through HKDF |
| SealedProtocol | ENG6 messages: one content key, per-recipient wrapping, signed inner header, refill keys and roster carrier |
| JoinProtocol | QKJ4/QKG4/QKA4: request, recipient-encrypted invitation, receipt, owner-signed roster |
| JoiningFlow | Fresh and resumed requests, bounded saved invitations, pending cleanup |
| JoinPhrase | EJP2 remote joining files: passphrase normalisation and strength rule, the CPace exchange around the request and invitation, the outer AES-GCM layer, one request per passphrase |
| CPace | CPACE-X25519-SHA512 (draft-irtf-cfrg-cpace-21): generator by Elligator2, scalar multiplication with low-order points refused, session key |
| JoinBootstrap | QKB1 single-QR/NFC packet, one-time KEK, transport key and check-code derivation, owner pinning |
| NearbyJoinDialog, JoinNfcService, LocalJoinWire, LocalJoinSession, SecureCaptureActivity | Foreground nearby joining: local-only hotspot or same Wi-Fi, QR display and scan, NFC, EJW1 frames, ordering and approval |
| Vault | Atomic encrypted storage of identity, pools, groups, rosters and history metadata; loaded secrets live only in an unlocked session |
| PasswordLock / PasswordCipher | Passphrase (Argon2id) envelope for the first-step secret; optional biometric envelope |
| PinBox / PinLock | PIN as part of the vault key, persisted attempt counter, panic PIN, crypto-erase wipe |
| Protocol, Packets | Shared crypto helpers and bounded binary framing |
| Inbox, MessageRecord | Conversation grouping, typed-message handling, in-app preview classification and the stored message record |
| Expiry | Signed expiry rules |
| QrImage | Native QR rendering with finder self-check and alternate mask selection |
| CameraActivity | Live camera input for key generation; no video or audio saved |

```mermaid
flowchart LR
  Step1[Passphrase or fingerprint] --> Secret[First-step secret]
  PIN[4-digit PIN] --> Argon[Argon2id]
  Secret --> HK[HKDF]
  Argon --> HK
  HK --> Master[Vault master key]
  Master --> Vault[Encrypted local storage]
  Vault --> Keys[Identity, key pools, group secrets, rosters]
  Keys --> Seal[Hybrid sealing and signing]
  Seal --> Packet[ENG6 file or text]
  Packet --> Carrier[User-selected messenger]
```

## Keys and algorithms

- **Identity:** Ed25519 + ML-DSA-65 signing keys and an X25519 agreement key, made on the phone from Entropy seeds and stored only in the passphrase vault (decision 7). Public size 2,016 bytes; private 96 bytes of seeds. Packets carry both signatures (64 + 3,309 bytes) and both must verify. The fingerprint is a SHA-256 of all three public keys.
- **Backup key:** X25519 + ML-KEM-768, signed with Ed25519, replaced every 30 days; the old private half is kept 365 days. Used when no one-time key is left (shown as "Reduced protection").
- **One-time keys:** X25519 + ML-KEM-768, signed with Ed25519, numbered, per contact (default 100), each used for exactly one message and deleted after that message is authenticated and decrypted. Refills travel inside messages (up to 10 per message).
- **Owner reserve:** 20 public one-time keys each member gives the owner on joining, so later members can message them at full protection from the first message.
- **Group secret:** 32 bytes per group from fresh OS randomness with the camera digest as extra salt input. It is the HKDF salt of every wrapping key.
- **Wrapping key per recipient:** HKDF-SHA-256 over four X25519 results (identity and backup/one-time keys with a fresh ephemeral key) and an ML-KEM-768 secret, salt = group secret, info "Enigma/PQX3DH/v1".
- **Content:** AES-256-GCM with a random 32-byte content key, fresh nonce and 128-bit tag.
- **Vault master key:** random 32 bytes. Vault format 3 encrypts with AES-256-GCM, fresh 12-byte nonce and AAD "Enigma-vault-v2".
- **Passphrase:** 12-128 characters. Argon2id v1.3 with 16-byte salt, 64 MiB, three iterations, four lanes (Bouncy Castle low-level implementation; no global provider). It protects a 32-byte first-step secret, and the device Keystore key quietkey.vault.v1 encrypts the envelope again (password.qkl).
- **PIN:** the master key is AES-GCM encrypted under HKDF(first-step secret, Argon2id(PIN)) (decision 12).
- **Optional biometric key:** a separate authentication-bound Keystore AES key (BIOMETRIC_STRONG via AndroidX BiometricPrompt and CryptoObject) that wraps the first-step secret. It replaces only the passphrase step.
- **Randomness:** Entropy mixes SecureRandom with camera digests and accelerometer/gyroscope readings through HKDF into an HMAC-DRBG; OS randomness is the foundation and the extras are not a measured guarantee (decision 10). The vault master key and the PIN salt use SecureRandom only.

Keys and plaintext exist in process memory during use. Byte arrays are cleared where practical, but Java cannot guarantee complete erasure. The device Keystore keys are not configured for per-operation authentication (except the biometric key); a compromised executing app could potentially use them.

## Locked-session workflow

On first use the user chooses and repeats a passphrase, a 4-digit PIN and a panic PIN (default 9999, must differ from the PIN), then names the device and completes camera setup (at least five seconds and 60 frames). The PIN fields use a number pad drawn by Enigma, with the phone keyboard suppressed for them, so no third-party keyboard sees the PIN.

Every unlock takes the passphrase or fingerprint, then the PIN. Before the second step no groups, history or group secrets are loaded. A wrong passphrase incurs a persistent increasing delay capped at 60 seconds (not a defence against offline guessing; Argon2id is).

PIN state lives in files/pin.qkp under the Keystore key: failure count, panic PIN, check value, salt, nonce and the encrypted master key. The count is written to disk before each PIN check, so closing the app does not reset it; a correct PIN resets it. Five wrong PINs, or the panic PIN, call `PinLock.wipe`: delete every Keystore alias first, then files, cache, shared preferences, databases and no-backup storage, then ask Android to clear application data. Android cannot uninstall an app, so an empty app remains. Wrong PINs count only after the first step succeeds. The PIN screen shows the attempts left; Security & unlock warns while the panic PIN is still 9999.

Installs from before the PIN are asked to set one, with the passphrase, before anything else; that re-wraps the passphrase envelope with a new first-step secret and turns biometric unlock off until it is enabled again. A vault from 0.6.0 (format 1) or an early 0.7.0 build (format 2) is detected and kept unchanged; Enigma shows "New keys needed" and only a passphrase-confirmed Start fresh replaces it.

Leaving Enigma locks it, clears visible data and queues disposal of loaded secrets; screen-off always locks. Camera setup, document pickers and handing a message to another app (2.0.1) get a two-minute allowance, scanning the joining code five minutes, the Wi-Fi prompt 90 seconds. A generation counter rejects results from an obsolete session. Fresh passphrase entry is required before readable-file export, reset, passphrase change and biometric configuration; Change PIN also asks for it. There is no passphrase recovery.

## Joining: nearby (single QR or NFC tap, then Wi-Fi) and remote files

Joining is a separate layer from message encryption. It delivers one group's secret, settings, owner-signed roster and key supplies to one approved device. Message keys are derived per message and never reuse joining keys.

```mermaid
sequenceDiagram
  participant A as Group owner A
  participant B as Recipient B
  A->>A: Invite → Nearby; start local-only hotspot; bind listener; fresh 32-byte KEK
  A-->>B: QKB1 as one QR or NFC tap (SSID, passphrase, IP/port, KEK, owner fingerprint, expiry)
  B->>B: Join → Scan or tap; Wi-Fi network request; fresh signed QKJ4
  B->>A: QKJ4 in EJW1 frame (AES-GCM, key = HKDF(KEK))
  A->>A: Show check code = HKDF(KEK, SHA-256(QKJ4)); owner confirms codes match; persist grant
  A->>B: QKG4 encrypted only to B's X25519 + ML-KEM keys, owner-signed, group + roster + key supply
  B->>B: Verify; require owner == QKB1 fingerprint; show same check code; user confirms; commit
  B->>A: QKA4 signed receipt with key supply for A
  A->>A: Verify pending grant; persist Joined
  A->>B: Done
```

### Protection layers for the group secret

1. Wi-Fi WPA2/WPA3 of the temporary local-only hotspot or shared private Wi-Fi. Not relied on: the QR reveals the hotspot password and a spoofed access point is assumed.
2. One-time KEK from QKB1. HKDF-SHA-256(KEK, "Enigma/join-bootstrap/v1", "transport") keys every EJW1 frame (AES-256-GCM, fresh 12-byte nonce, header as AAD).
3. QKG4 recipient encryption and owner signature: X25519 (ephemeral and static) plus ML-KEM-768 to the joiner's backup key (info "Enigma/invite/v4"), AES-GCM over group ID, name, expiry, secret, roster and key supply, header binding the owner key, B's fingerprint, request ID and lifetime. Holding the KEK does not open it. B refuses any invitation whose owner fingerprint differs from QKB1.

QKJ4 carries B's public keys, name, a random 16-byte request ID, B's backup key and 20 reserve keys for the owner, and a signed lifetime of exactly five minutes (nearby) or, for remote files, one hour, one day, seven days or 30 days (JoinProtocol.FILE_WINDOWS); any other lifetime is refused. QKG4 carries 100 one-time public keys for B; QKA4 carries 100 for the owner. Packet limits: request 64,000, invitation 600,000, receipt 200,000 characters, roster 256 KiB.

### Owner side

Groups → group → Invite new recipient offers, as app-styled buttons with one-line explanations: **Nearby: scan or tap** (recommended), **Nearby on the same Wi-Fi** and **By Signal or file: open their request**. Nearby asks for ACCESS_FINE_LOCATION+COARSE (API 26–32, maxSdkVersion 32) or NEARBY_WIFI_DEVICES with neverForLocation (33+) only when chosen, then NearbyJoinDialog calls WifiManager.startLocalOnlyHotspot. SSID/passphrase/security come from the reservation (SoftApConfiguration on 30+, WifiConfiguration before). The hotspot address is the private IPv4 that appears on a Wi-Fi/AP interface after start (polled up to six seconds; falls back to an address ending .1). Same-Wi-Fi mode uses the current Wi-Fi network's link address. A ServerSocket binds to that address only on port 45873 (ephemeral if busy) before QKB1 is built with the bound port.

QKB1 ("bootstrap-v1", about 250 characters) contains mode, SSID, passphrase, security type, IPv4, port, KEK, owner fingerprint and expiry (five minutes). It is rendered as one QR (QrImage self-checked mask) and published to JoinNfcService. From 0.6.0 to 2.5.4 the owner also called NfcAdapter.setDiscoveryTechnology(FLAG_READER_DISABLE, FLAG_LISTEN_KEEP) on Android 15+ while the code was shown. 2.5.5 removes it: with it, neither phone saw the other in either direction on the owner's current phones, and it was never confirmed on phones. The owner's poller has nothing to read, because the recipient is in reader mode, which turns its own card emulation off. If the owner's phone ever shows Android's tag screen during a tap, Enigma locks and joining closes (a manual check). Since 2.5.3 the owner also makes JoinNfcService the foreground preferred service (CardEmulation.setPreferredService, re-applied on resume, unset on every exit), and the service declares shouldDefaultToObserveMode="false"; on Android 15+ observe mode is turned off if it is on. Otherwise a wallet app could keep the NFC controller silent to the recipient's reader (observe mode) or win the tap's routing. If the owner's NFC is off, the screen says so instead of "NFC: ready to tap". Since 2.5.4 both nearby screens show one NFC line kept current on resume and on NfcAdapter.ACTION_ADAPTER_STATE_CHANGED: off (with a **Turn on NFC** button opening Settings.Panel.ACTION_NFC under a 90-second handoff; Android gives apps no way to switch NFC on), no card emulation on the owner, or ready. JoinNfcService reports a matching SELECT to the owner's screen ("the other phone touched this one"); the recipient's reader mode plays the platform sound on discovery and the screen says it is reading the code, so a failed tap shows which side never saw the other. The listener allows at most five failed initial connections with ten-second reads, accepts one verified request, clears the NFC payload, shows the check code in the Invite consent dialog and proceeds only on **Codes match · Invite**. JoiningFlow.invite persists the Invited grant before sending QKG4. The hotspot reservation, listener and KEK are released on success, Cancel, failure, lock or the five-minute deadline.

### Recipient side

Groups → Join group offers **Nearby: scan or tap** (recommended), **By Signal or file: make my request** and **By Signal or file: open the invitation**; the nearby screen's button is **Scan QR code**, matching the owner's on-screen instructions. Nearby creates a fresh signed QKJ4, then accepts QKB1 from the ZXing ScanContract (SecureCaptureActivity, FLAG_SECURE, five-minute handoff) or from NFC reader mode (IsoDep select of AID F0454E49474D4101, then chunked reads). Android disables reader mode whenever the activity pauses (for example the QR scanner); MainActivity.onResume re-arms it while the recipient is still waiting, otherwise the phone would read the owner as an "Empty tag" (fixed in 0.6.0 after phone testing). After parsing it shows the check code. Hotspot mode on API 29+ uses WifiNetworkSpecifier + ConnectivityManager.requestNetwork (no Internet capability, 60-second timeout, 90-second handoff for the system prompt); API 26–28 shows the SSID/passphrase for manual connection. Same-Wi-Fi mode uses the current Wi-Fi network. The socket is bound to that Network and connects to the QKB1 address, then the network's private gateway. LocalJoinSession runs request → invitation → receipt → done. The accept callback verifies QKG4, requires the QKB1 owner, then shows the check code and owner fingerprint for **Join group**.

### Shared rules

B checks its active request, intended fingerprint, signatures, lifetime, GCM, owner-signed roster and membership before committing trust; all member public keys import together and duplicate groups are refused. Consumed joining IDs are retained separately from groups. The owner shows Invited until QKA4 (nearby) or B's first verified message, which also clears B's cached invitation. The receipt cannot grant membership.

The encrypted vault retains at most 64 pending invitation records (exact request, group, member, ciphertext, expiry and roster revision). A consumed request may resume only its still-pending exact grant with the member present and unblocked; an unchanged roster returns identical ciphertext. Removing a member or group, or a fresh request, cancels cached grants while the used-ID ledger (maximum 10,000) is kept. A stale receipt cannot confirm a replacement grant.

LocalJoinWire EJW1 uses a 4-byte magic, 1-byte mode, 1-byte type, 4-byte per-direction sequence and 4-byte length. Payload limits follow the packet limits above; Done is exactly "Joined". Encrypted bodies add a 12-byte nonce and 16-byte tag. Ordering, direction, type, sequence, downgrade and size are enforced. Cancel, lock, background or destruction closes transport and cancels approvals. No background listener is installed except the NFC host card emulation service, which serves nothing unless an invite screen is open.

### Remote joining by file (Signal, email, USB)

Implemented in 1.1.0 with a passphrase tag (EJP1: PBKDF2 key, HMAC over each file). 2.5.0 replaced the tag with a CPace exchange (EJP2), because the tag let anyone holding a request file test passphrase guesses offline. EJP1 files are refused with an update hint.

```mermaid
sequenceDiagram
  participant B as Joining phone
  participant A as Owner phone
  Note over A,B: Agree a passphrase by voice (4+ words)
  B->>B: Choose lifetime; QKJ4 request; sid = SHA-256(domain || 0 || QKJ4); G = generator(phrase, domain, sid); ya random; Ya = X25519(ya, G); keep ya, Ya in vault
  B->>A: EJP2:R . Ya . QKJ4 (share sheet: Signal, email, USB)
  A->>A: Verify QKJ4; show name and fingerprint; type phrase; one request per phrase; Invite
  A->>A: yb random; Yb = X25519(yb, G); K = X25519(yb, Ya); key = HKDF(ISK); wrap QKG4
  A->>B: EJP2:I . Yb . (request tag || nonce || AES-GCM(key, QKG4))
  B->>B: Request tag matches; K = X25519(ya, Yb); open outer layer (one try); verify QKG4; Join
  B->>A: First ENG6 message: owner marks B Joined
```

**CPace (class CPace).** The CPACE-X25519-SHA512 suite of draft-irtf-cfrg-cpace-21 with the initiator/responder transcript. generator(PRS, CI, sid) hashes lv_cat("CPace255", PRS, zero padding to one SHA-512 block, CI, sid) with SHA-512, takes 32 bytes, clears bit 255 and maps the result to a curve25519 u-coordinate with Elligator2 (RFC 9380, Z = 2; BigInteger arithmetic, not constant-time). scalarMult is Bouncy Castle's X25519 on that point, refusing an all-zero result (low-order input). sessionKey is ISK = SHA-512(lv_cat("CPace255_ISK", sid, K) || lv_cat(Ya, ADa) || lv_cat(Yb, ADb)). CPaceTest checks all of these against the draft's appendix B.1 vectors.

**Enigma's use of it (class JoinPhrase).** PRS is the normalised passphrase in UTF-8; CI is "Enigma/join-pake/v1"; sid is SHA-256("Enigma/join-pake/v1" || 0 || QKJ4 text), so the exchange is bound to the exact signed request; ADa is "request" and ADb is "invitation". The outer key is HKDF-SHA-256(ISK, salt sid, info "Enigma/join-pake/v1/invitation"). The outer layer is AES-256-GCM with a fresh 12-byte nonce and AAD "EJP2:I" || sid || Ya || Yb, over the decoded QKG4 packet. The invitation body starts with the first 16 bytes of sid (public), so an invitation for another request is recognised before any key is tried. There is no separate key-confirmation message: opening the outer layer confirms the key.

1. B: **Join group → By Signal or file: make my request** asks how long the request should last (1 hour, 1 day, 7 days highlighted, 30 days), then for the passphrase (JoinPhrase.requireStrong: at least 4 words and 16 characters after normalisation, which lower-cases and folds spaces, dashes, underscores, dots and commas). It makes a fresh QKJ4 with that lifetime, runs JoinPhrase.request, stores the request in Vault.joiningRequest and ya || Ya in Vault.joiningKey (the passphrase is not stored), and offers **Share** (FileProvider `enigma-join-request.enigma`, application/octet-stream) or **Save file**.
2. A: opening the file from another app (ACTION_VIEW/SEND, handled after unlock; receiveFile routes files that start with `EJP2:` or `EJP1:`) or through **By Signal or file: open their request** asks which owned group (if more than one), verifies the QKJ4 signature and lifetime, and shows the device name and fingerprint with the passphrase box. The owner's phone cannot check the passphrase at this point. On **Invite**, JoinPhrase.claim records SHA-256("Enigma/join-phrase-used/v1" || 0 || passphrase) → request ID in Vault.joinPhrasesUsed (at most 1,000) and refuses a passphrase already recorded for a different request; the same request may be invited again (re-send). JoiningFlow.invite then runs unchanged, JoinPhrase.invitation wraps the QKG4, and the file is shared as `enigma-invitation.enigma`. If JoiningFlow.invite refuses, the passphrase record is removed again.
3. B: opening the invitation checks the request tag, opens the outer layer with the stored ya, then runs JoinProtocol.accept (unchanged checks), shows the owner fingerprint and member count, and commits on **Join**; commitJoin clears joiningRequest and joiningKey and records the request ID as used. If the outer layer does not open (JoinPhrase.WrongPhrase: different passphrases or a changed file), the request ID is recorded as used and joiningRequest and joiningKey are cleared before the error is shown, so nothing else can be tried against that request. A damaged file, a low-order Yb or an invitation for another request is refused without cancelling.
4. B's first verified message marks B Joined on A and cancels the cached grant. There is no confirmation file. Nearby joining is unchanged (five minutes, check codes, QKA4 over the local link); starting a nearby request clears a waiting file request's stored ya.

The app marks this method as less secure than nearby joining: one short sentence under the two By Signal or file buttons, a small note under the passphrase box that points to SECURITY.md, and the guide's "Joining from a distance" section. Limits are in SECURITY.md, "Remote joining by file".

### Group membership and roster updates

Every message carries the owner-signed roster and its revision in an encrypted carrier. Receivers adopt a higher revision after the packet is authenticated, so a member who joined later is learned about as soon as any message carrying the newer roster arrives. When C joins after B, the owner's roster passes C a reserve key of B's and B one of C's, so B and C message each other at full protection from the first message. Only the owner admits and removes members. Removing or blocking a member (or deleting a group, or adopting a roster that drops someone) deletes the keys shared with every person who is no longer a trusted member of any group on the device (`KeyPools.forgetAllExcept`), including this device's unused one-time private keys issued to them.

## Messages: ENG6 sealing and opening

ENG6 (2.0.0) is ENG5 (0.7.0 to 1.1.0) plus two signed fields for the chat: whether the message went to everyone in the group, and who is @mentioned. The key agreement, wrapping and signatures are unchanged. An ENG5 file or `ENG5:` text is refused with "made by an older Enigma (before 2.0)… ask the sender to update"; nothing is opened.

**Sending.** The user types in a conversation (or attaches a file). The conversation decides the recipients (up to 50): everyone in the group for its group chat, otherwise exactly the conversation's people. Optional expiry and View once.
1. The content is encrypted once with a random content key (AES-256-GCM).
2. For each recipient, take an unused one-time key from that recipient's pool for this sender (or their backup key), make a fresh ephemeral X25519 key, run the X3DH steps, encapsulate an ML-KEM-768 secret to the same key, derive the wrapping key with HKDF using the group secret as salt, and wrap the content key.
3. The outer header carries opaque key IDs, ephemeral public keys and ML-KEM ciphertexts (1,088 bytes each), not fingerprints. Each recipient finds its entry by its own key IDs.
4. Inside the encryption: the signed inner header ("Enigma/sealed/v3": group, roster revision, sender, message ID, every recipient and key ID, content hash, expiry, view-once flag, name and type), the Ed25519 + ML-DSA-65 signature, fresh signed one-time keys for each recipient (the refill), the sender's current backup key, the roster carrier and, last, the **everyone** flag and the **mentions** list (fingerprints, at most 50). Only recipients can be mentioned; sealing and opening both refuse anything else. In the typed text each mention is the character U+FFFC; every reader shows "@" plus their own name for that member ("@You" for themselves), so names are never sent.
5. Ephemeral private keys are deleted at once. The sender's plaintext copy is stored in the vault history (not for view-once).

**Forward secrecy (implemented scope).** Opening a one-time-key message deletes that key's private half (KeyPools.consume, after authentication and decryption), and sealing deletes the ephemeral keys, so a captured ENG6 copy cannot be reopened later from either phone. Not covered: the readable vault history (last 200 opened or sent items, up to 150 MiB; removing a group deletes its items; view once is never stored), received messages not yet opened, backup-key messages (backup private halves are kept 30 + 365 days), and future messages after an identity compromise (no ratchet). Refill: each message carries up to KeyPools.REFILL (10) new one-time public keys per recipient, with at most KeyPools.POOL (100) outstanding per contact; when the limit is reached the oldest outstanding keys are re-sent so keys lost with an undelivered message are replaced. SECURITY.md has the user-facing table.

Because the signature covers the full recipient list and sits inside the encryption, a recipient cannot re-wrap a signed message for someone else and have it accepted as addressed to them (surreptitious forwarding). Every recipient sees the recipient list, like an email "To:" line.

**Receiving.** Find the entry addressed to this device's key IDs, recompute the wrapping key and unwrap, decrypt, verify both signatures, check the device is in the signed recipient list and the group and roster revision match. Only then: delete the one-time private key, store the plaintext in the vault, verify and store the refill keys, and adopt a newer roster. A replay of a one-time-key message fails because the key is gone; backup-key messages use the replay log. Entries arrive in any order. A file that cannot be parsed shows one plain explanation (older format, other keys, damaged) and opens nothing.

**Empty pool.** The sender uses the recipient's backup key; both phones show "Reduced protection" on that message until a refill arrives.

**Limits.** Content up to 50 MiB held in memory (no chunked streaming yet); outer header 256 KiB, inner 2 MiB, per-entry 4,096 bytes; `ENG6:` text uses the same packet in base64 and whitespace is stripped on paste.

## The app

- **Tabs:** Chats (default), Groups, Device.
- **Conversations (2.0.0).** Inbox builds them from the encrypted history. A message whose signed everyone flag is set belongs to its group's **group chat**. Any other message belongs to the conversation with exactly its people: the sender and signed recipients, minus this device. One other person makes a **direct chat**; several make a **small chat** (for example "Sam, Jo"). Keys: "*" for the group chat, otherwise the sorted fingerprints. The route a message travelled never changes its conversation. The Chats list shows one group chat per group (even before its first message), then direct and small chats, newest first, each with a preview ("You:" or the sender's name, "@You" highlighted when this device is mentioned). Records written by 1.x read as one-recipient messages and appear as direct chats.
- **New chat:** choose a group, then **Group chat: everyone** or tick people. Groups → Manage members → **Message** opens a direct chat; group details → **Open group chat**.
- **A conversation:** a top bar (back, avatar, name and, since 2.0.2, exactly who gets what is typed: "To everyone (N): names" / "Direct · only name" / "Only names"; tapping it opens **Who gets these**, with Message someone privately or Open the group chat; the message box hint says "Message everyone" or "Message name"), a timer button for expiry and View once, then day separators and bubbles. Typed messages show their text in the bubble (bodies up to 64 KiB are decrypted for display into a memory-only cache cleared on lock); photos show a preview decoded on a background thread to at most 640 px (memory only, recycled on lock); other files show a file card. Group and small chats name the sender on incoming bubbles. A bubble that mentions this device has a highlighted border. Outgoing bubbles show how they left (↗ Signal, email, shared or text); there are no delivered or read ticks, because Enigma cannot see past a hand-over to another app. ⚠ marks reduced protection. Tap opens the viewer; long-press an outgoing bubble to send the same package again another way.
- **Composer:** + attaches a file (ACTION_OPEN_DOCUMENT, 50 MiB check), the text box, and send. In a conversation with more than one other person, typing @ offers its people; the chosen name is held as an Annotation span and becomes a U+FFFC placeholder and a mentions entry when sent (a mention whose text was edited is sent as plain text). Back leaves the conversation.
- **Routes.** The routes are **Signal** (ACTION_SEND with the .enigma file to org.thoughtcrime.securesms, only if installed), **Email** (2.0.2: ACTION_SEND aimed at each app that handles mailto:, opened directly when there is one, with subject "Enigma message"; 2.0.1 used a mailto: selector inside a chooser, which failed on the owner's phone), **Other app** (share sheet) or **Copy as text** (`ENG6:`; not for files). Send uses the chat's own route, else the **default way to send** (Device), else asks. 2.0.1: a **Send by: … ▾** button under the composer shows the route in use ("(default)" when it comes from Device) and changes it for this chat, to "Ask each time", or as the default for all chats; Device → **Default way to send** sets the default. Long-press send sends once another way. Both are stored in the vault (routes per group ID + conversation key, and defaultRoute). The manifest declares `<queries>` for the Signal package and mailto: only to offer these choices. 2.1.0: **Relay** is offered first when a relay is saved (see "Relay transport"); a chat without its own route uses the relay when everyone in it is on that relay, else replies the way the latest message came, else the default.
- **Handing over (2.0.1).** Handing a message to Signal, email or another app gives a two-minute allowance: Enigma stays unlocked while the owner is in that app (screen-off or the time running out still locks it), so Back returns to the chat. Coming back to Enigma ends the allowance it was paused under (2.5.1), so leaving it again locks at once; an allowance started on the way back (the joining phone's Wi-Fi prompt, started straight from the scanner result) is kept (2.5.2). 2.0.2 (owner request: the 2.0.1 "Did it send?" question on every return was annoying): on return the message counts as handed over without a question, and an **Undo** bar above the composer ("Handed to Signal. Didn't go?") removes it from this phone and puts the typed text back; ✕ hides the bar, and it also goes when the owner opens another chat, sends again or Enigma locks. If Enigma locked before the owner came back (screen-off or two minutes), the message stays "not confirmed" and tapping it asks. Long-press a sent bubble for It was sent, Send again another way, or Delete from this phone. Sending a confirmed message again another way does not ask. Removing a message does not return the one-time keys it used; they refill as usual.
- **Receive:** **Chats → Open received** (Open .enigma file or pasted text), or Android ACTION_VIEW/ACTION_SEND into Enigma (`content://` only, never Enigma's own FileProvider), only after unlock. Group routing reads the unauthenticated group ID from the packet only to choose the local group to verify against. After verification the message goes straight to its conversation (only View once opens its own screen) and a toast says who sent it, or that they mentioned you. A package already opened, for example the same message shared by Signal and again by email, is recognised by its message ID and shown once ("Already received").
- **Viewer:** after full verification and a durable commit, images (JPEG/PNG/WebP/GIF/BMP/HEIC up to 25 MiB, decoded subsampled to 2,048 px) and text (up to 1 MiB) are restored into a pre-sized in-memory buffer zeroed after decoding; other types show name and size. **Save to device** needs the passphrase and writes a readable copy outside Enigma. Outgoing items offer **Send again another way** and Save .enigma file (for USB).
- **Device:** setup status and name, version, guide, **Default way to send**, **Relay server**, fingerprint, rename, reset. **Security & unlock** has Lock now, passphrase change, **Change PIN or panic PIN**, biometric setting.
- **Relay server (2.0.1).** One relay for this phone, for every group (owner request). Added by scanning the relay's setup QR or pasting its `enigma-relay:1?` link (RelayLink: strict parsing; a blank host asks for the address). **Test connection** opens TLS 1.3 to that address, accepts only the certificate whose SHA-256 public-key pin is in the link (no certificate authorities), and (2.1.0) presents the access code on a send connection. Since 2.1.0 messages travel through it; see "Relay transport".
- **Groups:** create and join, a compact list, group details with Invite, members (each with **Message**), **Open group chat**, rename, remove.

**New chat (2.4.0).** One list: the groups (tap one to open its group chat), then everyone in your groups once each with the groups they are in. Ticking people shows a "Chat with …" button at the bottom; a small or direct chat lives inside one group, so people who share no group with those already ticked are greyed out, and the chat opens in the group they all share (the current group if it is one of them).

**Taking a photo (2.4.0).** 📷 in the composer asks for the camera permission if needed, then opens the phone's camera app (ACTION_IMAGE_CAPTURE) with an output file in Enigma's private cache (`cache/camera`, offered to that app through the FileProvider for this capture only). The picture is attached like any file, sealed when sent, and the plain file is deleted once the message is sealed, when it is removed from the draft, when the chat changes, on lock and at every unlock. The camera app writes the file directly; whether it also keeps its own copy depends on that app (standard camera apps do not when given an output file).

## Storage

- **groups.qkv:** vault format 3 under AES-256-GCM: identity, key pools, group secrets, rosters, aliases and blocks, replay logs (bounded at 100,000 per group), joining state, message metadata (2.0.0: one record per message with its signed recipient list, everyone flag, mentions and route; 1.x records read as one recipient) the remembered route per conversation, the default route, the relay join link (2.0.1) and whether each sent message was confirmed as sent (2.0.1; older records count as confirmed); 2.1.0: members on a relay (fingerprint → relay pin), who has been told this phone is on it, and each sent message's delivery receipts.
- **password.qkl:** the passphrase and device-key envelope for the first-step secret. **pin.qkp:** PIN state under the device key. **biometric.qkb:** optional biometric envelope.
- **files/history:** opened content, each file AES-GCM encrypted under a key derived from the master key and the file name. View-once content is never stored. **files/packages:** outgoing packages for Share again, with opaque UUID names.
- History keeps 200 items and up to 150 MiB of encrypted files; pruning follows a successful vault commit. Files shared via FileProvider are ciphertext from a non-exported cache path, cleaned after 24 hours. Backups are disabled.

## Expiry, removal, reset and limits

Message expiry defaults to none; choices are five minutes, one hour, 24 hours, seven days and 30 days, clamped to the group's ten-year local expiry. The signed timestamp is checked on opening, reopening and saving. Device clocks, modified clients and saved plaintext are outside this policy; View once likewise cannot stop another camera.

Removal blocks local use of the identity and deletes the keys held for it (see Group membership) but does not erase a secret from that person's phone. For revocation, create a fresh group and invite only remaining members. Reset requires the passphrase and the exact typed RESET; Android clears the app's data and the empty app remains. Forgotten-passphrase reset through Android Settings is destructive, not recovery.

Limits that remain:
- The design and code are not independently audited. Enigma's own combinations need particular test coverage.
- Forward secrecy covers captured copies, not the readable vault history (see Messages). It depends on deleting keys. Flash storage and Java memory cannot guarantee erasure. Backup-key messages have weaker forward secrecy until the backup key is replaced.
- No post-compromise recovery: a thief who unlocks the phone can impersonate its owner until the owner is told and the member rejoins.
- Stored history is exactly as safe as the vault unlock (passphrase or fingerprint, plus PIN).
- The hybrid algorithms protect against one algorithm family failing. They do not protect against bugs in Enigma, Bouncy Castle or Android, or a compromised phone.
- Someone who controls the phone at root level and also has the passphrase or a fingerprint can bypass the wrong-PIN count: root can use (not extract) the device Keystore key to read pin.qkp and then try all 10,000 PINs, each costing one Argon2id run. Without the first step this is not possible.
- Backup and one-time keys carry an Ed25519 signature only, to keep key pools small (an ML-DSA signature would add 3,309 bytes per key). They only travel inside packets with a hybrid signature or inside the owner-signed roster. A group owner who could also forge Ed25519 could swap another member's keys in a roster; that needs an insider and a broken Ed25519, and reading messages would still need X25519 or ML-KEM to fail as well.
- INTERNET permission is held for the local joining socket and the relay; Android has no permission limited to the local network. Without a relay, messages never use the network. With one, the relay sees IP addresses, timing, padded sizes and mailbox IDs (see "Relay transport").
- AES-256-GCM is the only content cipher; it is not considered at risk from quantum computers, so no second symmetric layer was added.
- The external messenger sees who sends files to whom, when and how large. A trusted, malicious or compromised owner can introduce deceptive names or devices. The app cannot prevent a recipient forwarding plaintext, a message being sent to the wrong contact, external cameras, malicious keyboards or a compromised OS.

## Decisions (agreed with the owner, 29 October 2026)

1. **Owner loss**: the owner may name a second admin, who can also send signed group updates. Without one, a lost owner phone means rebuilding the group in person.
2. **Removal**: removing a member also replaces the group secret. The new secret travels inside the signed update to each remaining member.
3. **Own compromise**: the member tells the owner, who sends an update marking the old identity revoked. The member then rejoins in person with new keys.
4. **Multiple recipients**: every recipient sees the signed recipient list, like an email "To:" line.
5. **Camera reseeding**: whenever the camera is already in use, for example when joining. There is no extra prompt.
10. **Motion sensors as a second extra source**: the generator also mixes in accelerometer and gyroscope readings (values plus timing) gathered while Enigma is open and unlocked. These sensors need no Android permission, and they still contribute when the camera is broken, covered or dark. The microphone was considered and rejected: it adds little beyond the camera and would need audio-recording permission. As with the camera, OS randomness remains the security foundation; sensor input is not a measured entropy guarantee.
6. **Format change**: all members rejoin in person for 0.7.0.
7. **Key storage**: vault only (owner's choice, 29 October). The Keystore generates keys internally, so camera and motion randomness could not be mixed into them.
8. **Defaults**: 100 one-time keys per contact, 20 owner-reserve keys per member, up to 10 refill keys per message, and a new backup key every 30 days.
9. **Empty pool**: send using the backup key with a "reduced protection" mark rather than refuse.
11. **Two algorithm families** (30 October 2026): to guard against a break in one algorithm, every key agreement combines X25519 with ML-KEM-768 (FIPS 203) and every packet signature combines Ed25519 with ML-DSA-65 (FIPS 204). Reading a message needs both agreement algorithms broken (and the group secret); forging one needs both signature algorithms broken. RSA was considered and rejected: it fails to the same quantum attack as X25519 and its key generation is too slow for one-time key pools. Costs: an ML-KEM public key is 1,184 bytes, each recipient entry gains 1,088 bytes, each signature is 3,373 bytes and each identity 2,016 bytes. Packet limits were raised to match.
12. **Two-step unlock with wipe** (30 October 2026): passphrase or biometrics, then a 4-digit PIN. Five wrong PINs, or the panic PIN (default 9999, changeable), erase Enigma's keys and data. The PIN is part of the vault key, so a copied file cannot be PIN-guessed without the first step.
13. **Remote joining by passphrase** (31 October 2026, owner request): joining by file uses a passphrase agreed by voice instead of a live check code, a seven-day request instead of five minutes, the share sheet instead of save-and-copy, and no confirmation file. "Never expire" was not adopted: a request works once, and seven days keeps an old file in a chat harmless.
15. **Chat 2.0** (29 November 2026, owner request): conversations work like a messenger. Each group has a group chat to everyone, separate from direct (one person) and small chats (chosen people), so one-to-one and one-to-many never mix. @mentions are signed inside the message and shown with each reader's own names. The same conversation works whichever way a message travels (Signal, email, any app, text, later the relay), with one thread and no duplicates. The message format changes to ENG6, so every member needs 2.0.0 (prototype; no compatibility with 1.x packages). Status shows only what Enigma knows: how a message was handed over. Delivered and read ticks wait for the relay. Sharing still locks Enigma (2.0.1: after a two-minute allowance, with a "Did it send?" check on return).
17. **Open relay, no owner** (5 December 2026, owner decision): "the relay should act as an encrypted standpoint that anyone who sets up the relay server can join". Anyone with the relay's join link may use it; there is no claim, owner key, group list or access list on the relay (the 29 November design had them). It must not be less secure than Signal: send connections are anonymous, packages are padded, only a mailbox's own phone can collect from it, and every package is end-to-end encrypted and signed as before. Members tell their groups which relay they use; chats where everyone is on the relay send by relay by default, replies go back the way a message came, and every incoming message says how it arrived.
16. **Route choice and one relay setting** (29 November 2026, owner request after testing 2.0.0): the remembered route was hard to change and Back from Signal landed on the lock screen with the message already shown as sent. 2.0.1 adds the Send by button, a default way to send, the handover allowance and the "Did it send?" check. The relay is a single Device setting used for all groups, not set per group; R2 will offer it to the groups this phone owns.
18. **CPace for remote joining** (10 December 2026, owner request after a review of the joining design for a planned white paper): the EJP1 passphrase tag could be guessed offline from a copied request file. The owner chose a password-authenticated key exchange (CPace) in the same two files, one try, a lifetime the joiner chooses, and a plain statement in the app that this method is less secure than nearby joining. No fingerprint read-back was added; people can compare fingerprints themselves. The owner set aside the photographed-QR scenario for nearby joining; it is recorded in SECURITY.md as an untested limit.
14. **Optional self-hosted relay** (29 November 2026, owner request; first design, partly superseded by decision 17 and built in 2.1.0): groups that want delivery without Signal may run their own relay on a Pi, computer, server or spare phone. It is a transport only: it forwards the unchanged ENG6 packages, holds them only until collected (default 7 days, memory only by default), never takes part in joining, and does not replace manual sharing. Multiple relays per group for redundancy; signed Delivered and optional Read receipts; check-in chosen per person (only when open, a fixed interval, or instant through UnifiedPush). Firebase push rejected because every relay would need the developer's Firebase key or a central gateway. See "Relay transport" and the 29 November design after it.

## Verification and future work

Executed build and test evidence is recorded in VERIFICATION.txt, not inferred from this design. Automated checks cover the pure-Java protocol classes (87 JVM tests at 2.1.0, plus 16 relay tests) and emulator tests including an end-to-end relay test against the real relay program and emulator PIN, vault and screenshot tests; physical-phone joining, messaging and the panic PIN were checked by the owner on two phones with the 0.7.0 build, and the 1.0.0 number pad has been checked on an emulator. Remaining manual checks are listed in TESTING.md.

Planned work, not implemented: reserve replenishment; an explicit "Send group update" button; a second admin who can sign updates; replacing the group secret when a member is removed (decisions 1-3); chunked streaming for large files; a dedicated personal file vault or recovery design if requested; accessibility and device-size coverage; an independent security audit; the relay parts not built yet (listed under "Relay transport"). These are not claims about the current build.

## Relay transport (implemented in 2.1.0)

**Status: built and tested, 5 December 2026 (stage R2, owner decision 17).** This section describes the code as it is. What is still planned is listed at its end; the first relay design of 29 November 2026 follows in the next section as history.

### What it is

A relay is a server the owner runs (a computer, Raspberry Pi or cloud machine) that carries Enigma packages between phones. It works alongside Signal, email and the other routes, not instead of them. One relay is one setting per phone (Device → Relay server) and serves every group on that phone.

**Open access by join link (decision 17).** The relay has no owner, no claim, no groups and no access lists. Anyone holding its join link can use it: `enigma-relay:1?host=…&port=…&pin=…&code=…` carries the address, the SHA-256 pin of the relay's TLS public key and a 16-byte access code. Sharing the link is how people are let in; restarting the relay with `--new-code` shuts out everyone who only has the old link. The relay never takes part in joining a group and never sees a group secret.

### ERL2, the relay link

Every connection is TLS 1.3 to exactly the pinned key (no certificate authorities). Frames are a type byte, a 4-byte big-endian length and a strictly parsed, bounded body.

| Frame | Direction | Body |
|---|---|---|
| CHALLENGE 0x01 | relay → phone | "ERL2" + 32-byte random challenge |
| HELLO 0x02 | phone → relay | access code, then mode 0 (send) or mode 1 (mailbox: Ed25519 identity key + signature) |
| WELCOME 0x04 | relay → phone | mode + mailbox ID (zeros for send) |
| PUT 0x10 / ACCEPTED 0x11 | phone ↔ relay | package ID (16 bytes), 1-64 mailbox IDs, padded package (at most 64 MiB) |
| WAIT 0x20 / ITEMS 0x21 | phone ↔ relay | mailbox only: wait up to 30 s for something, then list (ID, size) |
| GET 0x22 / ITEM 0x23 | phone ↔ relay | mailbox only: one package |
| DONE 0x24 / OK 0x25 | phone ↔ relay | mailbox only: collected; deleted for this mailbox |
| ERROR 0x7F | relay → phone | code + text |

- **Send connections are anonymous.** They show only the access code, so the relay cannot tell who sent a package (the idea behind Signal's sealed sender). The app opens a fresh send connection for each send.
- **Mailboxes.** A member's mailbox ID is the first 16 bytes of SHA-256("Enigma/relay/mailbox/v2\0" ‖ relay pin ‖ the member's Ed25519 identity public key). Every group member can compute it from the signed roster; different relays see unrelated IDs. To open its mailbox a phone signs "Enigma/relay/mailbox-auth/v2\0" ‖ challenge ‖ pin ‖ key with its identity Ed25519 key (the classic half of the hybrid identity; the label keeps it apart from every other Enigma signature). Only that phone can list, fetch and delete what waits there; anyone with the link can drop packages in.
- **Padding.** Before it leaves the phone a package becomes a 4-byte length, the package and zeros up to the next power of two (at least 1 KiB) or, above 1 MiB, the next whole MiB. The relay and the network see only that size; a note and a short message look the same.
- **The relay program (`enigma-relay.jar`).** Packages are held in memory only, until every addressed mailbox has collected them or the hold time ends (default 7 days, `--hold-days` 1-30). Limits: 256 MiB and 5,000 packages per mailbox, and `--max-memory-mb` (default 1,024) in total. A retry of the same package ID with the same content is accepted once; a different package under a queued ID is refused. Nothing is logged. The state folder holds the TLS key (`relay-tls.p12`; the keystore password is fixed, so the folder's permissions are the protection: on macOS and Linux the relay makes the folder owner-only, rwx------; on Windows it keeps the permissions of the folder it is in), `relay-state.properties` with the access code only, and `join-link.txt` and `join-qr.png` (the current join link and its QR, rewritten on each start and code change; they carry the access code, so the folder is as sensitive as the link). The join QR is shown at start and on demand: typing `join` in the relay's console prints the QR and link again, `qr` also opens the picture, `new-code` changes the access code while running and shows the new QR, `status` shows queued counts, and `java -jar enigma-relay.jar --show-join` prints the saved QR from another window. Output uses the console's own character set so the block QR draws on Windows code pages. Without `--public-host` (and unless bound to 127.0.0.1) the relay puts this computer's local network address in the join link: the first IPv4 private address on an active, non-virtual interface, preferring 192.168.x; VPN, Docker, VM and bridge interfaces are skipped. `enigma-relay.jar` is kept at the root of main beside Enigma.apk for download; RELEASE_NOTES.md lists versions with links to older APKs. An R1 state's unused setup code becomes the access code, so a printed R1 link keeps working.

### In the app

- **Primary and backup relay (2.2.0).** The phone can save a second relay (vault `relay2`) as a backup. It collects from both while unlocked (one thread per relay), and tells its groups about each relay it connects to, through that relay. Sending by relay tries one relay at a time and moves on only if a relay doesn't accept the package (connection failure, refusal or no ACCEPTED reply; the delivery receipt ✓✓ is not waited for): first the relay every recipient is on, preferring the primary, then the other one. If the primary failed and the backup accepted, a toast says so. If neither accepts, a dialog says "Both relays are down" (or "The relay is down" with only one), lists each relay's error, keeps the message marked not sent and offers **Send by Signal** when Signal is installed (otherwise another way) or Later; tapping the message later offers Try the relay again, Send by Signal or Another way. "Make it the primary relay" swaps the two; removing the primary promotes the backup; the same relay can't be both. The relay program is unchanged.
- **Sharing a relay from a phone (2.3.0).** Each saved relay with an access code has "Share this relay (QR)" (or "Share the backup relay (QR)") on Device → Relay server. It shows the relay's join link as a QR (the same address, key pin and access code the relay prints), its address and how to scan it on the other phone, and warns that anyone who scans it can use the relay. Nothing is sent anywhere; the screen is protected from screenshots like the rest of the app.
- **Collecting.** While Enigma is unlocked and a relay with an access code is saved, a background thread keeps a mailbox connection open and long-polls (25 s). Each package is opened on the worker exactly like a received file (same verification, same duplicate check by message ID, same history), then deleted from the relay. Packages this phone can't open (damaged, wrong group, already opened) are deleted from the relay too. Connection failures retry after 5 s, doubling up to 60 s. Locking stops the thread. A new message redraws the chat and shows a toast unless that chat is open; if Enigma is busy with other work when it arrives, the redraw happens when that work ends (2.5.1).
- **Sending by relay** (route `relay`). The message is sealed and stored as for every route, then left in each recipient's mailbox through a send connection. It counts as sent (✓) once the relay accepts it; if that fails it stays "not sent" with Try again or Send another way, and nothing is handed to another app.
- **Notes between phones** (RelayControl). Two kinds, each an ordinary ENG6 package (end-to-end encrypted and hybrid-signed) named `enigma-note`, never shown as a message: `relay` ("I collect from the relay with this pin") and `got` (a delivery receipt for message IDs). When a phone connects it tells every member of every group once per relay (vault `relayTold`); a phone that hears from a member on its own relay answers once. A phone that opens a new message from the relay sends the sender a `got` note if that sender is on the same relay; the sender's bubble then shows ✓✓ (or ✓✓ n/m). Notes use one-time keys like messages and refill them the same way.
- **Route choice.** A chat's own route; else **Relay** when everyone the chat sends to is on one of this phone's relays; else the way the latest incoming message in the chat arrived (relay, Signal, email or text) when that route is available; else the Device default; else ask. The Send by button says why: "(all on relay)", "(how they wrote)" or "(default)".
- **Via tags.** Incoming bubbles say how the message reached this phone: via relay, via Signal, via email, via pasted text or via file. Signal and email are recognised from the app that opened the file (Activity referrer: Signal, Gmail, Outlook, Samsung Email, K-9, Proton Mail, Yahoo Mail, AOSP Email); otherwise it says "via file".
- **Screens.** Device → Relay server shows the address, the pin, the connection state, who in your groups is on this relay, and what the relay can and can't see. The chat header adds "· on relay" when everyone is, and Who gets these marks each person on your relay.
- **Stored** in the vault: the join links (primary `relay`, backup `relay2`), the relays each member said they collect from (fingerprint → up to four pins, comma-separated, newest first; a 2.1.0 entry is one pin) and who has been told, plus each sent message's receipts (`delivered`, recipients only).

### What the relay operator can and cannot learn or do

- **Cannot** read messages or notes, forge them (hybrid signatures), or tell a note from a message. Cannot see which group a package belongs to.
- **Cannot tell** who sent a package from the send connection itself.
- **Can see** the IP addresses of phones that send and collect, timing, padded sizes, which mailboxes receive packages, and, when a phone collects, that phone's Ed25519 identity public key. Timing and IP can link a send to the phone that collects from the same address.
- **Can** drop, delay or replay packages. Replays are refused by the opened-message log; a dropped message never gets ✓✓, and it can be sent again another way.
- **Anyone with the join link** can drop junk into mailboxes (rejected when opened, then deleted) or fill a mailbox up to its quota. Rotate the code to stop them.

**Compared with Signal.** Both encrypt end to end on the phone, hide the sender from the server's view of a send (sealed sender), pad messages, and leave the server seeing IP addresses and timing. Differences: you run this server; there are no accounts or phone numbers; Enigma's message keys are hybrid post-quantum. Signal's Double Ratchet heals after a compromise and Enigma's design does not (see Limits). Not independently audited.

### Not built yet

Sending through both relays at once, or failing over after a relay accepted a package but never delivered it (failover is on acceptance only); Tor or other NAT traversal built into Enigma (a phone reaches the relay on the same network, through a forwarded port, a public host, or a network the owner provides such as Tailscale; the documented route for a home relay since 11 December 2026 is a forwarded router port, with the relay started with `--public-host` set to the home's public address); collecting while Enigma is locked or closed, and push wake-ups; read receipts; several relays at once; removing one person without rotating the code; a disk spool; relay mode on a phone.

## Relay design of 29 November 2026 (history; superseded where it differs)

**Status: this was the first design, approved 29 November 2026. Stage R1 below was built to it. Since 2.1.0 the relay has no owner, claim, group or access list (decision 17), the link is ERL2, and the relay is set once per phone; "Relay transport" above describes what is built.** The parts still useful as plans are Tor, push wake-ups, several relays, the disk spool and relay mode on a phone. Names and limits here are targets and may change during implementation, and this section will be rewritten as implemented behaviour when it lands. An illustrated version with setup diagrams is [docs/relay.html](https://htmlpreview.github.io/?https://github.com/Tersy89/QuietKey/blob/main/docs/relay.html) ([source](docs/relay.html)).

### Purpose and principles

Some groups want messages to arrive without sharing each file through Signal. The relay is an **optional, self-hosted transport**. A group owner runs it on a Raspberry Pi, a computer, a cheap cloud server or a spare Android phone. Its only job is to pass Enigma's existing encrypted messages from one member's phone to another's.

Rules the design must keep:

1. **Optional, one setting per phone.** The relay is set once in Device → Relay server and serves every group that uses it (owner decision, 2.0.1; it was per group in the first design). A group without a relay works exactly as today. Nearby joining, remote joining by file and sharing messages through Signal, email or USB are unchanged.
2. **Transport only; it adds a layer and replaces none.** The relay carries the same ENG6 packets, byte for byte. Messages are still sealed to each recipient's one-time keys and the group secret, and signed with Ed25519 + ML-DSA-65. The relay link's own encryption (TLS, carried over Tor or a direct connection) is an extra outer layer and never stands in for ENG6 encryption. This is the same rule as joining, where a transport key never stands in for the recipient-encrypted invitation.
3. **Never part of joining or trust.** Invitations still go in person or by passphrase-checked file. The relay is never a key directory. It cannot add members, change the roster or vouch for anyone.
4. **Forward, don't store.** The relay keeps a message only until the recipient's phone has collected it, and drops anything uncollected after a hold time the owner sets. By default it holds messages in memory only. The sender's phone, not the relay, is responsible for a message until delivery is confirmed.
5. **Manual sharing always remains.** Every message can still be shared by hand. If no relay delivers a message, Enigma offers to share it through Signal or another app instead.
6. **No Google dependency.** Wake-ups use the open UnifiedPush standard through a distributor the group chooses, or no push at all. Firebase Cloud Messaging is not used (see "Why not Firebase push").

### Parts

| Part | Responsibility |
|---|---|
| Relay core (pure Java 17, no Android dependency) | ERL1 link protocol, admission, per-mailbox queues, hold-time expiry, quotas, push wake-ups. Shared by every way of running a relay, and tested by JVM unit tests like the existing protocol classes. |
| `enigma-relay.jar` | Standalone relay for Windows, macOS, Linux and Raspberry Pi (any Java 17 runtime). Also shipped as a Docker image. Prints a setup QR on first start. |
| Enigma "relay mode" (later stage) | The same core inside the Enigma app, running as a foreground service on a spare phone kept plugged in on home Wi-Fi. |
| Tor support (optional) | The relay's onion service and the app's Tor client for check-ins, using the Tor Project's official libraries. They start only for relays that offer a Tor route. |
| App: relay client | Relay settings (owner), registration, outbox, check-ins, receipts and message status in the app. |

### How phones reach a relay

Phones and the relay both sit behind home routers. A router lets connections go **out** but drops unexpected incoming ones, so a relay at home can only be reached if something makes it reachable. This is the same limit as hosting an OpenVPN server at home. Many home connections (CGNAT, common on 5G, fixed-wireless and some NBN plans) cannot accept incoming connections at all. The relay therefore offers two connection options, and can offer both at once.

```mermaid
flowchart LR
    A["Member's phone"] -- "Option 1: Tor client, only while checking in" --> T(("Tor network"))
    subgraph Home["Owner's home: router drops unexpected incoming connections"]
        OS["Enigma relay<br/>Pi, PC or spare phone"]
        RT["Home router<br/>public address + forwarded port"]
    end
    OS -- "onion service: outbound only" --> T
    B["Member's phone"] -- "Option 2: direct TLS" --> RT --> OS
```

**Option 1, Tor onion service (default for home relays).** Works on any home internet with no router setup.

- The relay runs a Tor onion service. It makes only **outbound** connections into the Tor network, so CGNAT and firewalls do not matter, and gets a permanent `.onion` address derived from its own public key.
- Phones act only as Tor clients, and only while checking in. They host nothing and stay connected to nothing.
- A phone and the relay meet at a Tor rendezvous point, with three Tor hops on each side. Neither learns the other's IP address, and Tor servers see only encrypted traffic.
- Costs:
  - a few seconds (sometimes up to about 30) to connect at each check-in, and slower large files;
  - roughly 10 to 20 MB more app size;
  - Tor is blocked on some networks (Tor bridges are a later option);
  - Enigma depends on the Tor network to carry relay traffic.

**Option 2, direct (faster, needs setup).** For relays whose internet has a real public address.

- The owner forwards one port on the router to the relay, using UPnP when the router allows it. Dynamic DNS gives a stable name if the address changes.
- Phones connect straight to it, with nothing in between.
- The relay sees members' IP addresses.

**Both options:**

- The link is TLS 1.3 to the relay's own long-term key. Its SHA-256 public-key pin travels in the owner-signed relay list, and phones accept only that key, never certificate authorities. On Tor, the `.onion` address authenticates the relay as well.
- Neither option replaces ENG6 encryption.
- Each relay entry lists the routes it offers, an onion address and/or a host and port, and phones try them in that order. The relay screen shows **Connected via Tor** or **Connected directly**.

**Bring your own network.** Owners who already run WireGuard or Tailscale can put the relay behind it and list its tunnel address as a direct route. Enigma does not embed these. Android allows one VPN at a time, so members using one cannot also use another VPN; the guide will say so. A cloud server with a public address is the option for owners with no home device.

**Phone as relay.** A spare phone works with the Tor option on any Wi-Fi. On mobile data it can only use Tor. It must stay plugged in with battery optimisation off.

**Tor is used openly.**

- No Tor code runs unless a group's relay offers a Tor route. A group without a relay, or with a direct-only relay, never starts Tor.
- Only the Tor Project's official libraries are used: the Android Tor library in the app, and the official Tor build or its Java binding in the relay. Versions are pinned and recorded in VERIFICATION.txt.
- What Tor is for, what it hides and what it costs is stated here, in SECURITY.md and in the user guide.
- Some workplace device management, firewalls or Windows antivirus may flag Tor. This is documented rather than hidden.

Enigma contacts only the routes in the signed relay list. Cleartext traffic stays forbidden.

### Setting up a relay (owner)

1. Run the relay. On first start it creates its TLS key, its onion address (unless Tor is turned off) and a one-time setup code. It shows them as a QR code, in the terminal, on a web page on localhost or on the relay-mode screen. The owner may add a direct route (host and port) if the router has a public address.
2. On the owner's phone: **Device → Relay server**, then scan the QR (built in 2.0.1, with Test connection). In R2 the owner's phone claims the relay by signing the setup challenge with a new **relay admin key** kept in the vault, and offers the relay to the groups it owns; the relay program already keeps a separate access list per group. From then on the relay accepts configuration only from that key.
3. The owner sets the relay's label, its routes and the **hold time**: default 7 days, maximum 30 days.
4. A group can list **up to four relays**. The list (address, port, TLS pin and label for each) becomes part of the owner-signed roster at a new revision. It reaches members inside the roster carrier of the owner's next ENG6 message, the same way roster updates travel today.

### Member access and mailboxes

- When a member's phone first learns that its group has relays, it creates a **relay key**: an Ed25519 key pair for that group, separate from its identity. Its **mailbox ID** is a 128-bit hash of the public half, so the relay never sees identity keys or fingerprints.
- **Registration.** The signed roster also carries a **group relay token**: 32 random bytes, encrypted with the roster so only members hold it.
  - A phone that presents the token but is not yet registered may do one thing: leave a small, rate-limited ENG6 control message for the owner's mailbox. That message carries its relay public key, signed by its identity inside the encryption.
  - The owner's phone opens it, checks the sender is a current member, adds the relay key to the group's **access list** and sends the signed list to every relay. The relay accepts only access lists signed by the relay admin key.
  - The owner's next roster tells members each other's mailbox IDs, and from then on that member can send and collect normally.
- **Removal.** When the owner removes a member, the access list drops their relay key and the roster carries a new group relay token. Each relay then refuses that key and discards anything queued for that mailbox. As today, removal does not erase what the removed phone already holds.
- Joining never uses the relay. A new member registers with the relays only after joining normally.


```mermaid
sequenceDiagram
    participant R as Relay
    participant O as Owner's phone
    participant M as Member's phone
    R->>R: First start: TLS key, onion address, one-time setup code
    R-->>O: Setup QR, scanned in Group details, Relays
    O->>R: Claim, signed with a new relay admin key
    O->>M: Next ENG6 message: signed roster with relay list and group relay token
    M->>M: Makes its relay key and mailbox ID
    M->>R: Token only: one sealed control message for the owner (relay public key)
    O->>R: Check-in: collects it and checks the sender is a member
    O->>R: Signed access list now includes the member's relay key
    O->>M: Next roster: members' mailbox IDs
    M->>R: Registered: send and collect normally
```

### The ERL1 link

ERL1 is a framed protocol over the pinned TLS connection, with bounded lengths and strict frame types:

1. **Hello and authentication.** The relay sends a random challenge. The phone answers with its relay public key and an Ed25519 signature over the challenge, the relay's TLS pin and the group ID. Registered keys get full access; the token-only state above gets the one owner-bound message.
2. **PUT.** Sends one ENG6 package with a message ID and the list of recipient mailbox IDs. The relay replies **accepted** once the package is queued for every listed recipient. That reply is the "Sent" tick.
3. **FETCH / ITEM / DONE.** The phone lists and downloads what is queued for its mailbox. DONE tells the relay to delete that mailbox's reference at once. The package itself is deleted when no mailbox still needs it, or when the hold time ends.
4. **PUSH-REGISTER.** Optionally gives the relay a UnifiedPush endpoint URL for this mailbox.
5. **ACCESS.** Owner only: a new access list, signed by the relay admin key.

Relay limits (targets): one package up to 64 MiB; 256 MiB queued per mailbox; a global queue cap set by the operator; rate limits for unregistered clients. When a queue is full the relay refuses the PUT, and the sender's phone tries again later.

**Storage mode.** Memory only by default, so nothing is written to disk and a reboot empties the queue. Senders then re-send, because their outbox still holds every unconfirmed message. A disk spool is an operator option for small devices; it stores only ENG6 ciphertext and deletes on DONE or expiry.

### Sending, the outbox and redundancy

```mermaid
sequenceDiagram
    participant A as Sender's phone
    participant R as Relay (one of up to four)
    participant P as Push distributor (optional)
    participant B as Recipient's phone
    A->>R: PUT ENG6 package (pinned TLS)
    R-->>A: accepted (Sent)
    R->>P: wake-up, no content
    P->>B: wake-up
    B->>R: FETCH
    R-->>B: ENG6 package
    B->>R: DONE (relay deletes it)
    Note over B: On unlock: open and verify as today
    B->>R: PUT receipt batch (ENG6 to sender)
    R-->>A: receipt (Delivered, Read)
    Note over A: Outbox entry cleared
```

- **Sending.** Sending is unchanged up to the sealed package. After sealing, the package goes into an **outbox**, which reuses the existing outgoing-package store. Enigma sends it to **every relay in the group's list**. Share again stays available on every outgoing item.
- **Outbox rules.** An outbox entry is kept until every recipient has sent a signed Delivered receipt, the message expires, or the user cancels it. On each check-in, packages that a relay no longer holds (it expired, rebooted or refused them) are sent again. After 7 days undelivered, the item offers **Share through another app** for the recipients still missing.
- **Redundancy.** Relays never talk to each other, so there is nothing to keep in sync. One working relay is enough. The recipient's phone collects from every relay and drops copies it already has, using the existing per-group opened-message log. A duplicate from a second relay is dropped silently, not shown as a replay error. The cost is one upload per relay.
- **Groups and multiple recipients.** One package with all recipients' entries is uploaded once per relay, listing each recipient's mailbox. This is the same package Enigma makes today for several recipients.

### Receiving and check-ins

Each person chooses how their phone checks in, per device:

| Setting | Behaviour |
|---|---|
| Only when Enigma is open | No background activity at all. Enigma checks each relay when the app is unlocked, and whenever **Check now** is tapped. |
| Every 15 min, 30 min, 1 hour or 6 hours | Android WorkManager periodic job. **Default: every 15 minutes.** 15 minutes is Android's minimum, and battery saver or Doze can delay checks. |
| Instant | A UnifiedPush wake-up makes the phone check at once. Without a distributor, a foreground service can instead keep a connection open, which shows a permanent notification and costs battery. |

**Background collection works while Enigma is locked.** The vault keys are not in memory then, so the phone cannot open, verify or reply to messages. It only downloads the ENG6 packages into a bounded inbox of ciphertext (200 MiB) inside app storage, sends DONE, and may show a plain notification: "New Enigma message", with no sender, group or content. When the user next unlocks Enigma, the packages are opened through the same verification path as a received file today. That is the moment the one-time keys are used and deleted and the item enters the readable history.

**View once** packages stay sealed in the inbox until viewed, as now.

**Why not Firebase push.** Android's built-in push is Firebase Cloud Messaging, a Google service tied to one developer's Firebase project. Sending a push needs that project's secret key. Every self-hosted relay would have to hold it, and anyone holding it could push to every Enigma user. The usual alternative is a central push gateway, which is the central server this design avoids. Even an empty push also tells Google which phone was woken, and when. **UnifiedPush** avoids both problems: the owner can run the ntfy distributor on the same Pi, the relay posts an empty wake-up to the member's endpoint, and members install the ntfy app. A member using a public ntfy server lets that server see the timing of their wake-ups. Firebase may be reconsidered only if the owner accepts Google seeing wake-up timing.

### Receipts

| Tick | Meaning | Vouched by |
|---|---|---|
| ✓ Sent | At least one relay accepted the package. | The relay (unsigned). |
| ✓✓ Delivered | The recipient's phone opened and verified it. | The recipient's phone (signed). |
| Read | The recipient viewed it in Enigma. | The recipient's phone (signed). Optional. |

- **Delivered and Read receipts are themselves ENG6 messages** to the original sender, with a receipt content type that never appears in the history. They carry the usual refill keys, so they do not drain key pools.
- **Batching.** One receipt message per sender per check-in lists every message ID delivered or read since the last one. Receipts never get receipts.
- **When Delivered appears.** It appears after the recipient **unlocks** Enigma, because only then can their phone open the message and sign. The message's detail screen also shows "Collected from relay", which is relay-reported and unsigned, so a sender can tell "their phone has it" from "they have opened Enigma".
- **Delivered receipts** are always sent, because the sender's outbox needs them.
- **Read receipts** default to on. Each person can turn them off, and turning them off also hides other people's read ticks from them. In groups the status shows counts, for example "Delivered to 4 of 6, read by 2".
- Receipts are sent only through relays. A message shared by hand gets no automatic receipt.

### What the relay operator can and cannot learn or do (planned)

- **Can see:** the timing and size of every package, members' IP addresses on direct routes (not on Tor, where it sees only Tor traffic), and which pseudonymous mailbox sends to which inside the group. With pushes enabled, it also sees push endpoints.
- **Cannot:** read any message or receipt, forge a message, forge a Delivered or Read receipt, add a member, change the roster, or learn names or identity fingerprints.
- **A malicious or broken relay can:**
  - drop, delay or withhold messages, which is handled by outbox retries, other relays and the Share fallback;
  - replay a package, which the opened-message log refuses;
  - claim "Sent" falsely, which is why Sent is not proof of delivery.
- **Link encryption is classical today.** TLS key exchange may be classical (X25519) unless the Java runtime offers the hybrid X25519MLKEM768 group. A future quantum attacker who records relay traffic would then learn link metadata. The ENG6 contents stay protected by the hybrid design.
- **A stolen phone's relay key** lets the thief collect that member's queued ciphertext, which still needs the vault to read, until the owner removes the member.
- The claim "messages never use the network" becomes "messages never use the network unless the group has a relay". SECURITY.md lists these trade-offs.

### Stage R1 as first built (29 November 2026; replaced by ERL2 in 2.1.0)

Kept as a record. The claim, access lists, groups and ERL1 frames below no longer exist in the code.

- **Module `relay/`.** Pure Java 17 with no Android dependency, built as a single `enigma-relay.jar` (Gradle task `:relay:relayJar`). Dependencies: Bouncy Castle 1.86 (`bcprov` for Ed25519, `bcpkix` for the self-signed certificate) and ZXing core 3.5.3 (the terminal QR).
  - `RelayWire`: frames, identifiers, Ed25519 relay keys, the signed access list and the setup link.
  - `RelayCore`: admission and queue decisions, with no sockets.
  - `RelayTls`: the relay's key and pinning.
  - `RelayServer`: TLS listener.
  - `RelayClient`: the phone side, used by the tests now and by the app in R2.
  - `RelayMain`: command line.
- **Running it.** `java -jar enigma-relay.jar [--port 8443] [--state DIR] [--bind ADDRESS] [--public-host NAME] [--new-setup] [--max-memory-mb 1024]`.
  - On first start it creates a P-256 key and a self-signed certificate (`relay-tls.p12`) and one setup code.
  - It prints the listening address, the key pin, and for each unused code the setup link and a terminal QR code.
  - The link format is `enigma-relay:1?host=&port=&pin=&code=`. The host is blank unless `--public-host` is given.
- **Saved configuration (`relay-state.properties`).** Unused setup codes, each claimed group's relay admin public key, and its latest signed access list. No package bytes are ever written. The TLS private key in the state folder is protected only by file permissions; the folder is listed in `.gitignore`.
- **Identifiers the relay sees.**
  - The group is a 16-byte hash: SHA-256("Enigma/relay/group/v1" || group ID), truncated. The relay never sees Enigma's group ID itself.
  - A mailbox is a 16-byte hash of the member's Ed25519 relay public key.
  - The owner's mailbox is the hash of the relay admin key, which serves as the owner's relay key.
- **ERL1 as built.** Each frame is a type byte, a 4-byte big-endian length and a body. Every field is bounded and the body must be fully consumed.

| Frame | Direction | Body |
|---|---|---|
| CHALLENGE 0x01 | relay → phone | "ERL1" + 32-byte random challenge |
| AUTH 0x02 | phone → relay | group, relay public key, token flag (+ 32-byte group relay token), Ed25519 signature over label, challenge, TLS pin, group and key |
| CLAIM 0x03 | owner → relay | group, admin public key, 16-byte setup code, Ed25519 signature over label, challenge, TLS pin, group, key and code |
| WELCOME 0x04 | relay → phone | role (0 token-only, 1 member, 2 owner) + own mailbox |
| PUT 0x10 / ACCEPTED 0x11 | phone ↔ relay | 16-byte message ID, 1 to 256 recipient mailboxes, package |
| LIST 0x20 / ITEMS 0x21 | phone ↔ relay | IDs and sizes waiting for this mailbox |
| GET 0x22 / ITEM 0x23 | phone ↔ relay | one package |
| DONE 0x24 / OK 0x25 | phone ↔ relay | collected: deleted for this mailbox |
| ACCESS 0x30 / OK 0x25 | owner ↔ relay | signed access list |
| ERROR 0x7F | relay → phone | error code + short text |

- **Rules as built.**
  - **Connections.** Only TLS 1.3. At most 128 connections. A phone has 15 seconds to authenticate, and an idle connection closes after 5 minutes. A frame before authentication is at most 4,096 bytes, and an oversized frame ends the connection.
  - **Claiming.** A claim needs an unused setup code and a valid admin signature. Each code works once, at most 8 codes can be unused at a time, and a group cannot be claimed twice.
  - **Access lists.** One must be signed by the group's admin key, name the same group and carry a higher revision. It sets the hold time (1 hour to 30 days, default 7 days) and the SHA-256 of the group relay token. It lists at most 1,000 members.
  - **Roles and re-checks.** A token-only phone may leave at most 20 notes of up to 64 KiB, addressed to the owner's mailbox only. Roles are re-checked on every request. A phone dropped from the access list is refused and disconnected, and packages still waiting for its mailbox are discarded.
  - **Queue.** Packages can be up to 64 MiB, with 256 MiB queued per mailbox and 1 GiB per relay by default (`--max-memory-mb`). Every recipient mailbox must be registered.
  - **Retries.** Re-sending the same ID and bytes is accepted once; the same ID with different bytes is refused.
  - **Deletion and expiry.** A package is deleted when every addressed mailbox has sent DONE, or when the hold time ends. Expiry is checked on each request and swept once a minute. The queue lives in memory only, so a restart empties it.
  - **Privacy.** The relay writes no per-connection log.
- **Not yet built:** Tor (R4), push wake-ups (R4b), the disk spool, Docker and relay mode on a phone (R5), and every app-side part (R2 and R3).

### Delivery stages

| Stage | Scope | Evidence before moving on |
|---|---|---|
| R1 (done) | Relay core and `enigma-relay.jar`: ERL1, admission, queues, hold time, memory mode | 14 JVM tests with simulated phones (RelayCoreTest, RelayServerTest): auth, wrong pin, unregistered limits, DONE deletes, expiry, quotas, access-list signature |
| R2 (done, 2.1.0, changed by decision 17) | Open relay by join link, ERL2, app sends and collects while unlocked, notes, delivery receipts, route choice, via tags | 13 relay JVM tests (16 with the join display and state-folder permissions); app JVM tests against the real relay (RelayLinkTest, RelayEndToEndTest); RelayFlowTest on a disposable emulator against `enigma-relay.jar` on the PC (10.0.2.2), with the test playing a second member: announce, receive, auto relay route, reply, receipt ✓✓ |
| R3 | Background check-ins, locked-phone inbox, receipts and status ticks | Emulator: locked collection, Delivered after unlock, Read on and off |
| R4 | Tor route: onion service in the relay, Tor client in the app | Emulator behind the PC's NAT reaches a home relay via Tor only; connect time and battery measured on the owner's phone; no Tor code runs for a direct-only relay |
| R4b | UnifiedPush wake-ups | Emulator with a local ntfy server |
| R5 | Multiple relays, removal and token rotation, disk spool, Docker image, Enigma relay mode | One relay stopped mid-test; removed member refused; owner's physical-phone check |
| R6 | User guide, security overview, README | Documentation checked against code |

Each stage updates this document, SECURITY.md, TESTING.md and VERIFICATION.txt in the same change, and moves its part of this section into the implemented description above.

## Change log

- 2.5.5 / 14 December 2026: the owner reports a tap is dead in both directions on 2.5.4 (no beep, no status on either phone), which means the owner's NFC controller is not answering at all. The one owner-side change common to both directions was 0.6.0's setDiscoveryTechnology(FLAG_READER_DISABLE, FLAG_LISTEN_KEEP), never tested on phones (0.6.0 VERIFICATION lists NFC under "not executed"). Removed.
- 2.5.4 / 14 December 2026: after 2.5.3 the owner reports NFC is on on both phones and tapping still does nothing. Adds tap feedback (recipient beep and status on discovery; owner status when its code is selected) and a Turn on NFC button when NFC is off, to find which side fails. The cause is still unknown.
- 2.5.3 / 14 December 2026: NFC tap joining did nothing on the owner's newer phones after QR joining was fixed in 2.5.2. No NFC code had changed since 2.4.0; the likely cause is the phones' wallet apps (observe mode on Android 15+, or AID routing). While the code is shown the owner now makes JoinNfcService the foreground preferred service, turns observe mode off where supported, and the service defaults to observe mode off. The owner's screen now says when NFC is turned off. Not testable on the emulator (no NFC); needs two real phones.
- 2.5.2 / 13 December 2026: fixes a regression in 2.5.1 that broke nearby joining (QR and NFC) on every phone. The joining phone returns from the scanner and at once starts a 90-second allowance for Android's Wi-Fi prompt; 2.5.1 ended it when Enigma resumed, so the prompt locked Enigma and closed joining. Enigma now remembers which allowance it was paused under and ends only that one. ScreenshotTest checks the scanner-then-Wi-Fi-prompt sequence; the check fails on 2.5.1 code. The S26 failure reported on 2.5.0 is not explained by this and is still open.
- 2.5.1 / 12 December 2026: fixes from the owner's test with a second phone (Galaxy S26). (1) Enigma did not always lock when the owner left it: after a handoff (scanner, file picker, Signal), coming back did not end the allowance, so leaving within the remaining two to five minutes did not lock. Returning to Enigma now ends it. (2) A relay message that arrived while Enigma was busy with other work was not drawn until the chat was reopened; it is now drawn when the work ends. (3) The message when a phone can't join the owner's joining hotspot now also suggests Nearby on the same Wi-Fi. ScreenshotTest checks (1) and (2) on the emulator; the lock check fails on 2.5.0 code. The nearby-hotspot failure on the S26 itself is not diagnosed.
- Relay program update / 11 December 2026 (app unchanged at 2.5.0): with only a home-network address in the join link, the relay says at start-up that the link works on the same Wi-Fi only, and how to forward its port and restart with `--public-host`. README, the user guide, docs/relay.html and SECURITY.md now say plainly that a relay at home is reachable from the same Wi-Fi only unless a forwarded port or a public server is used, and give the port-forward steps (CGNAT check, address reservation, dynamic addresses, what the open port exposes).
- 2.5.0 / 10 December 2026: remote joining by file uses a CPace exchange (EJP2) instead of the EJP1 passphrase tag: no offline guessing from the files, one try (one request per passphrase on the owner's phone; the first invitation that fails to open cancels the joiner's request), request lifetime chosen by the joiner (1 hour, 1 day, 7 days, 30 days), and a "less secure than Nearby" note in the Join group and Invite menus, under the passphrase box and in the guide. New CPace class; JoinPhrase rewritten; Vault.joinPhrasesUsed added; EJP1 files refused. 101 app JVM tests (new CPaceTest against the draft's vectors; JoinPhraseTest rewritten); ScreenshotTest drives the new screens on the emulator.
- 2.4.0 / 5 December 2026: take a photo in the chat (📷 beside +) and a simpler New chat screen (one list: tap a group, or tick people). 91 app JVM tests; ScreenshotTest covers both; the camera was also driven by hand on the emulator.

- 2.3.1 / 5 December 2026: the app is named "Enigma" on the phone (was "Enigma (test)"). Package ID unchanged (app.quietkey.debug), so it installs over earlier builds and keeps data.

- 2.3.0 / 5 December 2026: share a relay from a phone. Device → Relay server shows the join QR of a saved relay (primary or backup), so another phone can join without going to the relay computer. 91 app JVM tests (a shared QR scans back to the same link); RelayFlowTest opens the share dialog and decodes the QR shown on screen.

- 2.2.0 / 5 December 2026: primary and backup relay. The phone saves an optional second relay, collects from both, and sends through the backup when the primary doesn't accept a message; if both are down it says so and offers Signal. Members' relays are remembered as a list of pins (RelayChoice). 90 app JVM tests (new RelayChoiceTest), 16 relay tests; RelayFlowTest gains a failover test on the emulator against the real relay with a dead primary.

- Relay program update / 5 December 2026 (app unchanged at 2.1.0): the join QR and link can be shown at any time (`join`, `qr`, `--show-join`, saved `join-qr.png` / `join-link.txt`), `new-code` and `status` work while running, and the QR draws correctly in Windows consoles. The state folder is owner-only on macOS and Linux, the local network address is found when `--public-host` is not given, and `enigma-relay.jar` and RELEASE_NOTES.md are published at the root of main. 16 relay JVM tests (one runs only on macOS/Linux).
- 2.1.0 / 5 December 2026: relay stage R2 (decision 17). The relay is open to anyone with its join link (no owner, claim or access list) and speaks ERL2: anonymous send connections, mailboxes opened by an identity signature, padding, memory-only holding. The app sends by relay, collects while unlocked, tells groups which relay it uses, sends and shows delivery receipts (✓ / ✓✓), picks Relay when everyone is on it or replies the way a message came, and tags every incoming message with how it arrived. 87 app and 13 relay JVM tests; end-to-end emulator test against the real relay.
- 2.0.2 / 29 November 2026: fixes from the owner's 2.0.1 test. No "Did it send?" question on return: the message counts as handed over and an Undo bar takes it back. Email opens the mail app directly with the file attached (no selector inside a chooser). The chat header says who gets each message ("To everyone (N): names") and tapping it explains, with a way to message someone privately. The relay test failed on the owner's phone because Windows Firewall blocked Java on a Public network (no app change).
- 2.0.1 / 29 November 2026: fixes from the owner's first 2.0.0 test. Handing a message to Signal, email or another app keeps Enigma unlocked for up to two minutes, so Back returns to the chat; on return Enigma asks "Did it send?" (Yes / No, remove it and restore the text / Not sure); unconfirmed messages are marked. A Send by button under the composer changes the route; Device has a default way to send. Long-press a sent bubble: It was sent, Send again another way, Delete from this phone. Device → Relay server saves one relay for all groups (scan the QR or paste the link) and tests the pinned TLS 1.3 connection; no messages go through it yet. 82 JVM tests (new RelayLinkTest, against the real relay program).
- 2.0.0 / 29 November 2026: chat like a messenger. Group chats (to everyone), direct chats and small chats are separate conversations, decided by the signed recipient list and a new signed everyone flag; @mentions signed in the message (U+FFFC placeholders plus fingerprints, recipients only); bubbles with text, photo previews, day separators and senders; a composer with attach, @ and a remembered route per chat (Signal, email, share sheet, text); received messages go straight to their chat and duplicates arriving by another route show once; Back navigation. Message format ENG6 (inner v3); ENG5 refused with an update hint. One history record per message. 77 JVM tests.
- Relay stage R1 / 29 November 2026: new `relay/` module and `enigma-relay.jar` (ERL1 over pinned TLS 1.3, claim by setup code, owner-signed access lists, token-only registration notes, in-memory queues with hold-time expiry and quotas, terminal setup QR). The relay sees a hash of the group ID, not the ID. 14 JVM tests. The app is unchanged (1.1.0) and does not use the relay yet.
- Proposal / 29 November 2026: optional self-hosted group relay designed for owner approval (transport only over pinned TLS, reached through a Tor onion service by default or directly with a forwarded port; forward-and-forget queues; owner-signed relay list and access list; outbox with multiple relays; signed receipts; per-person check-ins with UnifiedPush). Not implemented; the build remains 1.1.0.
- 1.1.0 / 27 November 2026 (documentation): forward-secrecy scope written out (captured copies are protected; the readable vault history, unopened messages and backup-key messages are not); README claim corrected; refill limits stated; identity exchange, replay log and joining-file opening brought in line with 1.1.0 code. No code change.
- 1.1.0 / 31 October 2026: remote joining by file (Signal or any app). Request and invitation carry an EJP1 HMAC tag keyed by PBKDF2 of a passphrase agreed by voice; remote requests last seven days (nearby stays five minutes); files are shared through the share sheet and open from other apps; the confirmation file is gone (first message confirms). New JoinPhrase class and Vault.joiningKey; QKJ4/QKG4 formats unchanged apart from the accepted lifetime.
- 1.0.0 / 30 October 2026 (documentation): SYSTEM_DESIGN.md and SECURITY.md rewritten to describe only the 1.0.0 design; the 0.6.0 RSA, QKD3/file-v3 and QKJ1/QKG2/QKA1 sections were removed (they remain in git history).
- 1.0.0 / 30 October 2026: first release version after phone testing of 0.7.0 (joining between two phones, JPEG sending, panic PIN, old-format file refused). PIN entry uses an in-app number pad; files that cannot be parsed (older format, other keys, damaged) show one plain explanation instead of "Invalid packet size". No protocol or storage change.
- 0.7.0 / 30 October 2026 (branch, security review): removed or blocked members' keys are now deleted when they are no longer in any group on the device; prekey signature, root PIN-guessing, INTERNET permission and vault-key randomness limits documented.
- 0.7.0 / 30 October 2026 (branch): hybrid algorithms (X25519 + ML-KEM-768, Ed25519 + ML-DSA-65; ENG5, QKJ4/QKG4/QKA4, vault format 3) and two-step unlock (passphrase or biometrics, then a PIN; wipe after 5 wrong PINs or on the panic PIN).
- 0.7.0 / 29 October 2026 (branch): Ed25519/X25519 identities in the vault, camera and motion entropy, X3DH one-time keys with per-contact pools and owner introductions, multiple recipients, view once, readable history stored encrypted in the vault, 0.6.0 vault upgrade screen; RSA formats removed.
- Proposal / 29 October 2026: 0.7.0 message-security design recorded for owner sign-off (X25519/Ed25519, X3DH-style one-time keys with per-contact pools and owner reserve, multiple recipients, plaintext history in the vault, explicit owner group updates). Not implemented; the build remains 0.6.0.
- 0.6.0 / 28 October 2026: NFC joining fix (recipient reader mode re-armed after the QR scanner or any pause; owner polling disabled on Android 15+ while serving) after "Empty tag" was seen in phone testing; joining menus rebuilt as buttons whose names match the on-screen instructions; messenger-style Messages tab with conversations, Send (message or file → group → person) and Receive; typed messages sent as .enigma files by default with text packets as the alternative; received photos/text open in an in-memory viewer with Save to device as a separate step; Enigma accepts .enigma files and text opened or shared from other apps; Home tab removed.

- 0.5.0 / 28 October 2026: received text/files open in the group named by the packet and tolerate messenger line-wrapping (fixes "message did not decrypt" when another group was selected); nearby joining by one QR code or NFC tap over an app-started local-only hotspot or same Wi-Fi with a one-time KEK, owner-fingerprint pinning and six-digit check codes; manual file transfer for USB cables/any copy with a check code; USB accessory, typed hotspot code and multi-frame QR joining removed; CameraX dependency removed.

- 0.4.4 / 6 October 2026: USB-first joining, personal-hotspot alternative, QR deferred to fallback; AOA host/accessory adapter, temporary-code authenticated local frames, two-sided consent and automatic signed confirmation; foreground transport lifecycle and updated device guide.

- 0.4.3 / 5 October 2026: restore release 1 standard scanner/autofocus defaults; remove automatic camera switching and QR cycling; fixed square full-screen QR/camera areas with scrollable text; manual per-code success/continuation, explicit swap and completion screens; rendered-pixel/layout regressions at small screens and enlarged text.

- 0.4.2 / 5 October 2026: two offline camera paths with automatic/manual fallback and stride-aware CameraX decoding; smaller frames, verified QR masks and missing-frame progress; numbered joining instructions, paste transport, simple success and explicit fresh restart; persisted pending invitation resumption and removal cleanup with retained replay protection.

- 0.4.1 / 4 October 2026: AndroidX cryptographic biometric prompt and post-authentication GCM handling; API26-compatible joining calls; unified continuous scanner with full preview/focus/light/progress; smaller full-screen cycling QR frames; visibility toggles for password entry; compact Home/Groups/Device and updated guide. Message cryptography and recipient requirements remain unchanged.
- 0.4 / 4 October 2026: guided recipient-specific joining, signed directory transport, cycling QR collection, passphrase-encrypted local storage, optional biometric envelope, session locking/fresh authentication, corrected group/endpoint key derivation; living design and repository maintenance instructions added.
- 0.3: four tabs, mandatory recipient selection, encrypted unified history, message TTL and reset.

References: [Android Keystore](https://developer.android.com/privacy-and-security/keystore), [cryptographic biometric authentication](https://developer.android.com/identity/sign-in/biometric-auth), [Argon2, RFC 9106](https://www.rfc-editor.org/rfc/rfc9106.html), [HKDF, RFC 5869](https://www.rfc-editor.org/rfc/rfc5869), [local-authentication weakness, OWASP](https://mas.owasp.org/MASWE/MASVS-AUTH/MASWE-0020/).
