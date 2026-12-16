# Soriche

[한국어](README.ko.md)

*It learns from you and sifts your notifications.*

Soriche archives notifications from selected Android apps and uses OndolSaem to classify them on the device. It starts in observation mode. Automatic cleanup can keep an original, archive and remove it, or keep it and post one additional notification. Cleanup acts after Android posts the original.

<p>
<img src="docs/images/demo.gif" width="260" alt="Review an observation outcome in the archive and correct its notification category.">
<img src="docs/images/demo-auto-cleanup.gif" width="260" alt="See a sample notification automatically removed by a rule and open its archive entry.">
</p>

Observation and automatic cleanup are shown separately using sample notifications.

On first launch, Soriche opens a setup guide. You can reopen it in **Settings**. The theme follows Android, and **Settings → Language** lets you follow the system or pick English or Korean. Screenshots and screen recording are available by default. Enabling the optional archive lock blocks both inside Soriche.

1. Download the APK from [Releases](https://github.com/sonanjip/soriche/releases) (Android 10+). It is signed with the same key as the other [sonanjip](https://github.com/sonanjip) apps. A release build cannot be installed over a debug build: uninstall that first.
2. Install OndolSaem and prepare its decision and chat models. In Soriche Settings, check model readiness to request OndolSaem approval, then open OndolSaem and approve Soriche.
3. Open **Notification access** in Soriche Settings and enable Soriche in Android. Open **Settings → Managed apps** to choose apps individually or in bulk. When you search, bulk actions apply to the matching apps. The initial selection is empty.
4. Check the current mode above the archive filters. Each notification card shows its source, title and recorded outcome. Open it to review the decision and correct a category. Edit categories and rules under **Rules**, then enable **Automatic cleanup** when ready. Android controls whether Soriche can post its own alerts.
5. Open **Settings → Exception keywords** and add a keyword to keep originals and skip AI. Keywords match normalized text in the title, expanded body, and conversation messages. A keyword can cover all managed apps or selected profiles and packages.
6. If a removed notification should have stayed, open it and select **Wrongly removed**. Soriche immediately pauses the responsible rule. Review the affected scope under **Rules**, or add a more specific keep rule from the archived item.

Archive actions depend on Android's live intents. The archive can still display saved content after a restart. **Notify again** creates a Soriche notification. It cannot change source app read state. Android may redact sensitive content or withhold notifications under device and profile policies.

See [development](docs/development.md), [privacy](docs/privacy.md), and the [approved specification](docs/spec.md).

When upgrading, apps previously marked as active app exceptions are deselected in Managed apps. Their existing archive entries remain available.

To correct a category, open an archived notification and choose **Change category**. You can restore its original category later. With learning enabled, Soriche can reuse an unambiguous correction for future notifications with the same normalized text from the same app profile and channel. It keeps the original notification when applying that correction. The idle learner treats the correction as classification context.

**Settings** has four sub tabs: Connection, Cleanup, Learning and Archive. **Settings → Learning → View AI task failures** lists failed learning and classification attempts with the reason (for example, a request longer than the model accepts).

The **Rules** tab shows **Apply** and **Reject** for pending category defaults. A candidate that fails validation is recorded in Learning history. The Rules warning clears after a completed learning pass, and past failures remain in **View AI task failures**.

**Settings → Cleanup → Classify now** classifies the notifications that wait for charging and idle time. **Settings → Learning → Learn now** runs one learning pass right away, and **Learning history** lists every finished pass, also those that changed nothing.

**Settings → Test decision model** sends a short sample to OndolSaem. The archive shows when a notification was protected, when classification failed, and when the model answered without a confident category.

Classification compares the notification text (app name, title, body, conversation) against every category except **Other** and picks the highest score. When no category reaches 0.50 the result is marked uncertain, filed under **Other**, and the original is kept. For chat notifications, the app's own group-conversation flag decides between **Personal messages** and **Group messages**. With the default decision model (mDeBERTa NLI), ads are recognized reliably when they carry an ad label such as Korean "(광고)" or "(Ad)"; English ads without a label often stay uncertain.

**Removal summary** (on by default, **Settings**): when Soriche has removed 10 notifications, or 6 hours have passed with at least one removal, it posts one quiet summary with counts per app and category and the latest titles. Tapping it opens the archive filtered to automatically removed notifications, where you can mark a mistake as wrongly removed. Both limits are adjustable; timing is approximate.

**Settings → Battery** (also in the setup guide) shows whether Soriche and OndolSaem are excluded from battery optimization. Excluding both is recommended so archiving, classification, and cleanup are not delayed in the background. On Galaxy, also add both to **Never sleeping apps**.

## About the name

**소리체 (Soriche)** joins two Korean nouns: **소리** (*sori*, sound — here the chime of a notification) and **체** (*che*, a sieve). Like a kitchen sieve it lets what matters through and holds back the rest: notifications are sorted on the phone, kept, archived and removed, or raised again. Like its sibling apps it is a pair of everyday Korean words that is easy to say in English ("so-ree-che").

The backronym spells out what it does: **S**mart **O**n-device **R**ules for **I**ntelligent **C**lassification and **H**istory of **E**vents.

## License

[Apache-2.0](LICENSE). Copyright 2026 Taehun Kim. Models keep their own licenses (see OndolSaem).
