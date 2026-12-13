# Third-party notices

Soriche is licensed under the [Apache License 2.0](LICENSE), Copyright 2026 Taehun Kim.
It uses the components below. Versions come from [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

## Libraries (linked into the app)

| Component | Version | License |
|---|---|---|
| AndroidX (Compose BoM, Material 3, Activity, Core, AppCompat, Lifecycle, Room, WorkManager, DataStore) | see catalog (Compose BoM 2026.09.00, Room 2.8.5, WorkManager 2.12.0, DataStore 1.3.0) | Apache-2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | 2.4.21 / 1.11.0 / 1.12.0 | Apache-2.0 |
| OndolSaem client SDK | sdk-v0.8.1 | Apache-2.0 |

`org.json` is used by unit tests only and is not shipped.

## Models

No model is stored in this repository or bundled in the app. The decision and chat models are downloaded and run by the companion app OndolSaem, whose THIRD_PARTY_NOTICES.md lists the models and runtimes with their licenses.

The `demo` module (debug-only sample notification senders) is not part of the release.
