# Sparrow

Sparrow is an Android app for per-app network controls. Blocking uses Android's user-approved `VpnService`; it does not require root. Only apps marked as blocked are routed into Sparrow's local VPN tunnel, where their packets are discarded. Allowed apps use the normal network connection.

Android permits only one active VPN at a time. Sparrow requires system VPN approval and displays an ongoing foreground notification while blocking apps. Android or device manufacturers may still stop or restrict a VPN, so Sparrow cannot guarantee uninterrupted background execution. Boot restart is best effort.

## Build

The `Android build` GitHub Actions workflow installs JDK 17, Gradle 8.9, and Android SDK 35, then builds a debug APK. Download the APK from the workflow run's `sparrow-debug-apk` artifact. For a local build, open this directory in Android Studio with the same SDK and JDK versions.
