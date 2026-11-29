# Development and verification

Place the OndolSaem checkout next to Soriche and put `ondolsaem.dir=../ondolsaem` in `local.properties`. The checked-in Gradle wrapper uses the sibling SDK through composite substitution. The app targets Android 36, compiles with 37, and supports Android 29 and later. Source `scripts/env.sh` with Bash when using local Android tools.

Build with the emulator off. The wrapper script applies the workspace memory limits.

```sh
scripts/verify.sh assembleDebug assembleDebugAndroidTest testDebugUnitTest
scripts/verify.sh lintDebug
```

Then use one emulator. Install `app/build/outputs/apk/debug/app-debug.apk` and its test APK from `app/build/outputs/apk/androidTest/debug/`. Start Soriche, grant notification access from Android Settings for the real listener test, and run the test APK with AndroidJUnitRunner. The fake-model tests never require an OndolSaem installation.

```sh
adb shell am instrument -w -e realListener true io.github.taehunkim.soriche.test/androidx.test.runner.AndroidJUnitRunner
```

The real listener test posts a synthetic shell notification on an emulator and configures its package from the test process. This exercises the public notification listener path. Use a disposable emulator with no personal data because the tests clear Soriche's development archive. For the device matrix, verify standard, expanded, picture, messaging, progress, grouped, ongoing, and sensitive examples. Record the Android version, source app, archive fidelity, callback reason, and whether an original action survives process restart. Measure cold and warm classification latency, queue pressure, storage use, and idle interruption on hardware.

## Release build

Signing reads `NUNSORI_STORE_FILE`, `NUNSORI_STORE_PASSWORD`, `NUNSORI_KEY_ALIAS`, `NUNSORI_KEY_PASSWORD` (Gradle properties or environment; the same key as OndolSaem and the other sonanjip apps, so OndolSaem trusts Soriche without approval). Without them `:app:assembleRelease` builds an unsigned APK. Build only the app module (`scripts/verify.sh :app:assembleRelease`); the `demo` module is never released. The app version is `versionName`/`versionCode` in `app/build.gradle.kts`.

## Demo recording

`demo` is a debug-only app that posts sample notifications as two fictional apps (flavors `shop` → 한빛마트 / Hanbit Mart, `chat` → 모아톡 / Moa Talk). It is never part of Soriche's release. Build it with `scripts/verify.sh :demo:assembleShopDebug :demo:assembleChatDebug`, install both APKs, grant `POST_NOTIFICATIONS`, and post with an explicit broadcast:

```sh
adb shell am broadcast -f 32 -n io.github.taehunkim.soriche.demo.shop/io.github.taehunkim.soriche.demo.PostReceiver \
    --ei id 1 --es channel promo --es title "'(광고) 주말 특가'" --es text "'전 품목 할인'"
```

`--ei cancel <id>` removes one; `--es sender NAME` (with `--ez group true` for a group chat titled by `title`) posts a MessagingStyle chat. Each notification gets its own group so Soriche never sees an Android-made summary for them, though Android 16 may still bundle them visually in the shade. `docs/images/demo.gif` was recorded on the emulator with real OndolSaem models (`nli-mdeberta-v3-w8`, `chat-gemma4-e2b`): the app ran in English, about 20 "(Ad)" notifications were posted and swiped away one by one (mDeBERTa NLI rarely labels English ads without an ad label), then the first-capture time in the `learning` table was moved back two days and the screen stayed off while charging so the idle learning pass could run.

## Architecture

- `capture` hands notifications to a bounded archive queue and tracks active revisions. A second queue runs decision inference away from callbacks. An observation gap invalidates pending authority. Decision calls time out after 15 seconds, and items older than 45 seconds in the queue stay in the tray.
- `archive` stores one current snapshot per observed life, plus raw and normalized observations. Room schemas are exported. The 1 → 2 migration adds optional classification corrections and preserves existing archive entries. The 2 → 3 migration adds the optional group-conversation flag of chat notifications. Future schema changes require an explicit migration and a migration test. There is no destructive fallback.
- `rules` normalizes exceptions and resolves actions. The repository serializes settings changes with execution. The listener re-reads the active original before requesting cleanup. Removal stays unconfirmed until Android reports a matching callback.
- `learning` checks charging and the SDK idle state, persists a batch boundary, and sends bounded examples without tools. It validates the proposal against retained evidence, checks it against protected cases, and applies versioned changes atomically. WorkManager can retry an interrupted batch.
- `ui` exposes settings, editing, archive actions and feedback, and rule version history.

The listener can observe removal reasons, including click-induced removal. A reason does not establish that a person read the content. Android can omit notification content, deny access to a profile, or withhold actions. The managed-app picker uses launchable packages in profiles visible to Android's LauncherApps API. Reconnected baselines are for observation. Original pending intents are kept in a bounded memory cache and may expire independently. Android documents the callback behavior and OTP redaction in the [listener API reference](https://developer.android.com/reference/android/service/notification/NotificationListenerService) and [Android 15 behavior changes](https://developer.android.com/about/versions/15/behavior-changes-all#otp-redaction).
