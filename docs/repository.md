# Unity Android: repository scope

Part of [Unity](https://github.com/MukhilDharan5/Unity). [Core](https://github.com/MukhilDharan5/Unity/blob/main/docs/core.md), [Basic](https://github.com/MukhilDharan5/Unity/blob/main/docs/basic.md) and [Advanced](https://github.com/MukhilDharan5/Unity/blob/main/docs/advanced.md) describe feature boundaries, not additional repositories.

## Ownership

The Kotlin connectivity companion owns connections, protocol handling, permission flows and platform feature adapters. Phone and Messages own their separate applications and Android provider/role behavior.

Core comprises protocol, pinned TLS, credentials, connection lifecycle and generic routing. Ordinary sharing/notifications/media are Basic. Shizuku background clipboard/output access, scrcpy, remote unlock/input and device-specific routines are Advanced. The existing companion bundles both sets; it is not a Basic-only APK.

## Independent development

Build using `docs/build.md` from this repository; its SDK/JDK caches remain local and ignored. Phone/Messages integration uses explicitly bound Android IPC with signer/package checks and user consent. Their source adapters are maintained in the respective repositories. Installed Phone/Messages apps are needed only for their features, not as a second transport implementation.

The repository split preserves the current implementation and work in progress. It does not create tier-specific packages, enforce privilege isolation, change Android package identities/signers, or establish new physical-device/security validation. Keep protocol and IPC changes coordinated with the other affected repositories.

## Related repositories

| Repository | Purpose |
| --- | --- |
| [Unity](https://github.com/MukhilDharan5/Unity) | Documentation and tier definitions |
| [Unity Linux](https://github.com/MukhilDharan5/Unity_Linux) | Linux communication and platform app |
| [Unity Windows](https://github.com/MukhilDharan5/Unity_Windows) | Windows communication and platform app |
| [Unity Android](https://github.com/MukhilDharan5/Unity_Android) | Android connectivity companion |
| [Unity Phone](https://github.com/MukhilDharan5/Unity_Phone) | Android and Linux Phone apps |
| [Unity Messages](https://github.com/MukhilDharan5/Unity_Messages) | Android and Linux SMS apps |
| [Unity Continuity Companion](https://github.com/MukhilDharan5/Unity_Continuity_Companion) | Firefox extension and browser continuity |
