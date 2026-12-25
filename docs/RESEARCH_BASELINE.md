# RelayNet research stabilization audit — 2026-12-25

## Scope and provenance

Reviewed the supplied RelayNet.zip source snapshot, local Git history, app Gradle configuration, Android manifest/resources, mesh manager/service, message model and database, UI/view model, triage, audio/PTT, hardware stubs, transport and benchmark classes, and existing test sources. The snapshot HEAD and its cached origin/main were f1223ff88a36524bee5e196379eb5c136a0bfc01. It included uncommitted source changes (topology controller, topology tests, networking/watchdog, UI, permissions, APK share, benchmark). These are included in this candidate baseline rather than discarded. IDE-only changes, local.properties, caches and previous compiled outputs are not included in the review commit.

The public GitHub page was accessible through web lookup and displayed 16 commits; the uploaded local history contains 12 commits. A Git HTTPS connection failed certificate validation; the actual remote HEAD and divergence could not be reconciled. No GitHub write was attempted. Review/merge this branch against a freshly fetched remote before pushing. Do not force push or overwrite unknown remote work.

## Findings and changes

| Finding | Candidate change |
|---|---|
| Encryption returned plaintext on missing key or failure; CTR had no authentication | AES-GCM + explicit OAEP SHA-256/MGF1-SHA256; fail closed; bind immutable packet metadata through AAD; reject legacy directed frames and pin first-seen peer keys. |
| Delimiter substitution corrupted text with pipe/broken bar; incoming TTL and message IDs were weakly validated | MSG2 versioned, bounded UTF-8/Base64 frame; UUID and TTL bounds; receiver decrypts only its directed packets. |
| UI stored messages as SENT whether disconnected, callback absent or failure | SENDING → SUBMITTED if Nearby accepts submission; NOT_SENT / KEY_REQUIRED / TOO_LARGE otherwise. SUBMITTED is not delivery confirmation. No auto resend in this branch. |
| Private send target could change between UI composition and asynchronous transmission; SOS could be stored under private recipient; display matched peer names | Capture recipient before dispatch, explicit public SOS route, ID-based thread isolation, PTT target parsed separately. |
| Legacy SYNC_REQUEST exposed sender-side plaintext, receiver-decrypted content and filesystem paths | Unsafe legacy SYNC_* handling disabled. Durable DTN spool must retain original wire packets separately. |
| Duplicate check used non-atomic contains/add and only in memory | Synchronized bounded seen-set plus persisted message ID check for nontransient messages; physical hop count corrected (first receiver = 1). |
| Stopping service could be undone by late callbacks; accepted connections ignored pending budget | Check started state and include pending connections when limiting inbound sockets; guard late callbacks. Further radio race testing required. |
| Private conversation removal could delete unrelated public posts from same sender | Constrain deletion to private conversation records. Room singleton double check. |
| App advertised active LoRa failover and actual native Codec 2 | Mark hardware preview as future; bridge transmit returns false, native-ready flag requires a handle, audio lab is experimental. |
| ASCII tokenization ignored Urdu script | Unicode word boundaries, Urdu-script keywords/phrases, Roman Urdu and English rules; flood alerts and more accurate P0/P1 labels. |
| Benchmark reported RTT/2 as measured one-way delay and claimed multihop; timestamps used wall clock | Direct-link echo ratio/RTT using monotonic elapsed time; validate active session, sent sequence and timestamp; no invented one-way measurement. |
| Broad backup/file-sharing surface | Disable application backup and narrow FileProvider paths to cache and benchmark directories. |

## Verification (what was actually run)

- JDK 21 standalone smoke test: **8 passes** — Unicode round trip, fresh randomness, wrong key, recipient metadata tampering, initial TTL metadata tampering, ciphertext tampering, plaintext and legacy CTR rejection.
- Added Kotlin regression tests for frame encoding/decoding/TTL, Urdu/English/Roman Urdu classification and outgoing routing/status. Updated stale ViewModel expectations; injected dispatcher for deterministic JVM tests. **Not executed here**.
- Android build attempt (`bash gradlew :app:testDebugUnitTest :app:assembleDebug --offline`) failed before dependency resolution: missing Gradle 9.4.1 distribution, download network unreachable; SDK was not installed in this environment. No APK compiled, emulator or physical device tested.
- Source archive and patch should be treated as a **candidate**, not a verified release. Test both the Android provider's OAEP/GCM support and full app behavior after Gradle sync on the development machine.

## Remaining risks and decisions

The new MSG2/GCM protocol deliberately requires the same candidate app on every device. Do not mix with older builds. Group SOS and control-plane messages are plaintext and spoofable; there is no signed delivery receipt, peer authentication, revocation, identity recovery, adversarial replay policy or encrypted-at-rest database/Android Keystore. Existing six-character Android-derived IDs are collision-prone and must be replaced via a migration plan. A first-seen key can be poisoned by untrusted discovery; TOFU is not peer verification. Bounded TTL and neighbor caps are heuristics, not proof of a stable mesh at scale. Local history is not a durable outbound queue. Room's existing destructive migration fallback still needs migration tests before schema changes. Voice fragmentation, audio lifetime/background permissions, consent to live playback, PTT floor races, radio retry/backoff, route expiry/alternate-path gossip and instrumentation need physical tests. Phone numbers displayed in discovery and stored location/chat logs need privacy review. Classification precision/recall and calibration are unknown. Native vocoder and transport gateway are not production drivers. The legacy hardware binary frame truncates IDs and has no validated decoder; do not enable it. The old README's empirical figures had no traceable raw evidence in the supplied source; they are omitted from results.

## Next milestone — persistent delay-tolerant forwarding

1. Freeze and compile the candidate with a clean Android Studio setup; run all unit and instrumented tests. On two phones prove public, private, no-key failure, Urdu text, explicit SOS, return from background, and local privacy.
2. Create a separate persistent PacketSpool Room entity, original versioned wire bytes, message ID, destination, priority, creation/expiry time, remaining hop budget and per-peer forwarding ledger. Never store decrypted private payload in the forwarding spool.
3. Implement bounded store-carry-forward rendezvous via catalog / request / delivery using verified original frames only, controlled by packet lifetime, priority queue, chunk limit and per-peer budget.
4. Add recipient-authenticated acknowledgments and idempotent retry/recovery across process restarts. Distinguish queued, submitted, acknowledged, expired and rejected states. Introduce schema migrations.
5. Add identity keys protected by Android Keystore, signed message envelope and peer verification, followed by threat model and adversarial tests. Evaluate data protection and device identity migration before claiming secure.

## Research evaluation (proposed, no fabricated results)

| Experiment | Scenario | Measurements |
|---|---|---|
| Baseline | 2 phones, cellular data off, radios available | End-to-end message delivery, RTT, duplicate rate |
| Multi-hop | A↔B↔C with A/C verified outside direct connection, then 4–6 phones | Unique receiver-side PDR, hops, median/p95 end-to-end latency, transmissions per delivered message |
| Delay tolerance | A sends while C absent; B encounters C later, repeat with sender/relay process restart | Delivery under partitions, delivery delay distribution, expiry behavior, backlog growth |
| Adaptive topology | Fixed TTL/flooding vs adaptive TTL at matched message load | PDR, overhead, latency, energy drain and reconnection time |
| Security | Test invalid key, tampering, duplicate/replay, malicious peer and reboot | Reject/accept rates, no plaintext in relays, identity failure modes, encryption overhead |
| Bilingual edge triage | Independent labeled English, Urdu script and Roman Urdu messages; include negation/benign cases | Per-language precision, recall, F1, confusion matrix, inference latency; compare rule baseline with small offline model |

Collect raw CSV per trial, anonymized node labels, software revision, phone/API/build, topology, timestamps, exact payload length, run ID, repetitions and failures. Use direct-link echo ratio as a baseline only; receiver logs with unique IDs are required for end-to-end PDR. For one-way latency, establish clock synchronization/error bounds or use round-trip measurements without halving them as fact. Obtain consent and use synthetic, non-sensitive emergency messages; never represent this as a replacement for official emergency response systems. Hardware tests are a separate future extension.
