# RelayNet 2.0 — Smartphone Mesh Research Prototype

**Research title:** Design and Evaluation of a Secure, Delay-Tolerant Mobile Mesh Communication Framework with Bilingual Edge Intelligence for Disaster Response in Pakistan

RelayNet is an Android research prototype for communication when conventional Internet and cellular infrastructure is unavailable. It uses Google Nearby Connections (P2P_CLUSTER), local Room storage and on-device message classification. External radios are not required for the core phone-to-phone system.

**Status:** Experimental development baseline; not independently validated, not a production emergency service. No range, delivery, capacity, security assurance or latency claim is made without new reproducible field evidence.

## Modules

| Module | Status |
|---|---|
| Nearby phone mesh, persistent local chat, multi-hop flooding | Implemented; physical testing required |
| Bounded neighbor degree and adaptive message TTL | Experimental heuristic (not a scalability guarantee) |
| Private chat | AES-256-GCM content authentication and RSA-2048 OAEP key wrapping; first-seen key pinning; security review and identity verification still required |
| Public group chat and explicit SOS | Plaintext broadcast, optional last-known location attachment |
| Delay-tolerant store-carry-forward | Planned; insecure legacy history sync disabled |
| English, Urdu script and Roman Urdu triage | Local rule-based baseline, not a trained or validated ML classifier |
| PTT, voice notes and local audio lab | Experimental; PTT is single-hop; native Codec 2 is not wired/verified |
| Network telemetry | Direct-link ping/echo, measured RTT and echo ratio; not multi-hop application PDR or measured one-way delay |
| ESP32 + LoRa USB/BLE, hardware routing | Preview and interfaces only; future integration |

## Architecture

    Compose UI / RelayViewModel
        ├─ Local Room chat history (plaintext readable on local device)
        ├─ On-device triage rules → adaptive TTL
        └─ MeshService / MeshNetworkManager
             ├─ MeshWire MSG2 frame (UUID, sender, recipient, timestamp, TTL)
             ├─ CryptoEngine → AES-GCM / RSA-OAEP for directed traffic
             ├─ Nearby Connections P2P_CLUSTER
             └─ Experimental transport abstraction → future external radio

Messages are bounded, UTF-8/Base64-framed and deduplicated. Intermediate nodes decrement remaining TTL and forward ciphertext for directed traffic. Successful Nearby submission is labeled SUBMITTED, not end-to-end delivery. A receiver stores a readable message as DELIVERED locally. There is no signed delivery receipt or automatic retry queue yet.

### Compatibility and security

- This stabilization branch changes the data frame to MSG2 and private payload to ENC:GCM. Upgrade **all test devices together**. Old data frames and CTR private traffic are not accepted; the existing Room schema and stored local history are unchanged.
- Missing, invalid or changed pinned peer keys do not trigger plaintext fallback. First-seen key pinning is TOFU, not cryptographic peer identity authentication. Key reset/reinstall needs a defined verification/recovery workflow; do not use on sensitive real-world networks yet.
- The GCM tag authenticates encrypted content and immutable associated metadata (not sender identity). Public group traffic and control packets are not authenticated. Existing key preferences and readable chat files are not encrypted at rest; Android Keystore and signed identities remain work items.
- Old history synchronization is disabled because it serialized local plaintext and audio paths. The next phase must use a separate persistent wire-packet spool and acknowledgments, not export conversation databases.
- Voice notes beyond the bounded frame size are marked TOO_LARGE; fragmentation/file-transfer work is pending. LoRa preview never transmits or claims an active link.

## Build locally

Requirements: Android Studio / compatible Gradle JDK (JDK 17+ according to your AGP toolchain), Android SDK 36, and Gradle dependencies available. Physical Android API 26+ phones with Google Play services are needed for radio experiments. Retain your local SDK configuration; do not commit local.properties.

    git clone https://github.com/rashid-aziz-ee/RelayNet-2.0.git
    cd RelayNet-2.0
    ./gradlew :app:testDebugUnitTest :app:assembleDebug
    ./gradlew :app:connectedDebugAndroidTest

On Windows use gradlew.bat. Install the same debug APK on all devices and grant mesh permissions. Microphone access is needed only for audio testing.

The Java cryptography smoke test needs a JDK with compiler:

    sh tools/run-crypto-smoke.sh

See [stabilization audit and evaluation plan](docs/RESEARCH_BASELINE.md) for test status, limitations, experimental design and the next DTN milestone.

## Hardware roadmap (deferred)

Keep the ESP32 + LoRa USB-CDC / BLE preview, transport gateway, audio lab and future offline map options. Real hardware requires a tested driver, fragmentation/reassembly, regulatory checks, measured range/airtime and an independent evaluation. It is not part of the initial smartphone-only research results.

## Authors

- Rashid Aziz — Systems Architecture, Wireless Mesh Protocol Engineering, Android Jetpack Compose, Embedded Hardware Integration
- Ali Abd — Tactical Audio Engineering, Cryptographic Implementations, UI/UX
- Hamza — Field Testing, Telemetry Analytics, Protocol Validation

MIT License — see [LICENSE](LICENSE).
