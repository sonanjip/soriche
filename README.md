# Soriche

[한국어](README.ko.md)

Soriche archives notifications from selected Android apps and uses OndolSaem to classify them on the device. It starts in observation mode. Automatic cleanup can keep an original, archive and remove it, or keep it and post one additional notification. Cleanup acts after Android posts the original.

1. Install OndolSaem and prepare its decision and chat models. In Soriche Settings, check model readiness to request OndolSaem approval, then open OndolSaem and approve Soriche.
2. Open **Notification access** in Soriche Settings and enable Soriche in Android. Choose **Managed apps**. The initial selection is empty.
3. Review the archive and classification results. Edit categories and rules under **Rules**, then enable **Automatic cleanup** when ready. Android controls whether Soriche can post its own alerts.
4. Add **Exception apps** or **Exception keywords** to keep originals and skip AI. Keywords match normalized text in the title, expanded body, and conversation messages. A keyword can cover all managed apps or selected profiles and packages.
5. If a removed notification should have stayed, open it and select **Wrongly removed**. Soriche immediately pauses the responsible rule. Review the affected scope under **Rules**, or add a more specific keep rule from the archived item.

Archive actions depend on Android's live intents. The archive can still display saved content after a restart. **Notify again** creates a Soriche notification. It cannot change source app read state. Android may redact sensitive content or withhold notifications under device and profile policies.

See [development](docs/development.md), [privacy](docs/privacy.md), and the [approved specification](docs/spec.md).
