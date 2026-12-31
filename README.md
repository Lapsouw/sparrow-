# Sparrow

Sparrow is an Android app for per-app network controls and device cleanup. Per-app blocking uses Android's user-approved `VpnService`; it does not require root. Installed apps, including blockable system apps, are blocked by default, and newly installed apps are blocked on the next app scan. Apps the user allows bypass Sparrow's local sink tunnel. Core Android UIDs below 10000 and Sparrow itself cannot be blocked.

## Features and limitations

- The Phone dashboard samples device-wide receive/transmit counters while Sparrow is running, tracks a local-midnight daily total, and shows internal storage capacity. These are not carrier billing totals.
- The app grid includes installed apps, sorted by foreground-launch count over the last seven days. Android's Usage Access permission is optional; without it the app list falls back to alphabetical order. Usage data stays on-device.
- Storage cleanup only scans folders the user explicitly selects with Android's Storage Access Framework. Files are sorted and deleted individually after confirmation.
- Battery controls open Android settings. Ordinary apps cannot force-stop other apps or read full per-app battery consumption.
- Gmail cleanup lets a user choose a Google account, grant Gmail access, fetch all message metadata (not full bodies), sort and select messages in Sparrow, and permanently delete only after a separate confirmation. Deletion is irreversible from Sparrow. Google sign-in/consent is handled by Google Play Services; the mailbox review and cleanup remain in Sparrow. Sparrow does not save OAuth tokens or message content.
- Gmail requires a Google Cloud project with the Gmail API enabled, an OAuth consent configuration, and an Android OAuth client for `com.sparrow` with the signing certificate's SHA-1 fingerprint. The `https://mail.google.com/` scope grants broad mailbox access, including permanent deletion; Google may require app verification and additional security review before public distribution. Add test accounts to the OAuth consent screen while developing.
- Google Drive storage links open Google's website in a browser. Direct Drive cleanup is not implemented.
- Router administration opens the URL entered by the user in a browser. Sparrow does not collect router credentials. Router-wide traffic and quotas require router-specific integrations.
- Android allows only one active VPN at a time. Sparrow needs system VPN approval and displays an ongoing notification. Android and device manufacturers may still stop or restrict a VPN; boot restart is best effort.
- When upgrading from a version that used Sparrow's root firewall, the app makes a one-time attempt to remove its old `SPARROW` iptables chain. If root approval is denied, rebooting clears old in-memory rules.

## Build

The `Android build` GitHub Actions workflow installs JDK 17, Gradle 8.9, and Android SDK 35, then builds a debug APK. Download the APK from the workflow run's `sparrow-debug-apk` artifact. For a local build, open this directory in Android Studio with the same SDK and JDK versions.
