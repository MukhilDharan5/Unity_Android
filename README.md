# Unity Android

<img src="docs/images/companion-home.png" alt="Unity Android home screen" width="300"> <img src="docs/images/companion-overview.png" alt="Unity Android connection overview" width="300">

Current Android interface rendered by UI tests with an unpaired test device.

Unity **0.1.63** adds saved connection recovery details and acknowledged updates over Bluetooth or Wi-Fi. Install the matching Linux daemon for automatic address, port, Bluetooth adapter and authenticated TLS certificate updates. See [connection recovery](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/connection-recovery.md) for behavior and trust limits.

Companion **0.1.60** removes the concurrent-app count limit for independent phone app windows. Each owns a separate scrcpy/Shizuku session, and closing one leaves the others running. The matching Linux app uses native phone icons, window names and desktop identities.

Companion **0.1.58** hides Android’s on-screen keyboard for Unity virtual app windows, Android desktop and Samsung DeX. Type using the laptop keyboard; the policy is confined to each temporary virtual display.

Companion **0.1.57** adds separate Android desktop and Samsung DeX (experimental) choices, native scrcpy flex-display resizing and a session-scoped phone desktop launcher with app search, icons, a recent-app dock and freeform windows on supported phones. Use **Open desktop** from the matching Unity Linux Overview or Apps page. Phone apps and Shizuku access are required. Every desktop session forces per-display freeform mode 5. On Android 17+, the bundled server includes the [upstream desktop-display fix](third_party/scrcpy/README.md) for native window controls.

Companion **0.1.53** adds **Phone apps** under Screen sharing → Screen access. With the matching Unity Linux update, the desktop **Apps** tab lists launcher apps and opens the selected app in its own scrcpy virtual display. Enable Phone apps, scrcpy and Shizuku access; automatic unlocking uses the existing Wake and unlock phone permission and desktop keyring setup. The laptop can keep the phone’s physical screen off while the virtual display runs.

Part of [Unity](https://github.com/MukhilDharan5/Unity). This is an independent repository. See [repository scope and dependencies](docs/repository.md) and the [Core / Basic / Advanced definitions](https://github.com/MukhilDharan5/Unity/blob/main/README.md#unity-core-basic-and-advanced). The current sources are combined builds; separate tier builds are not implemented.


The current application is **Unity 0.1.63** (`org.unityconnect.companion`). The build scripts default to the original package; Preview and Preview Next are optional variants. Unity Phone owns all calling; Unity relays its data and events between your paired computers. Install **Unity Phone 1.0.1** for the approved original-package signer. [Phone setup](docs/phone-relay.md).

Unity 0.1.52 adds separate remembered camera/microphone permissions for each pinned computer. Enable them once in Media; authorized Shizuku starts the normal Android sensor foreground service when Unity is closed, with Android permission checks, indicators and a Stop notification retained. Revocation, unpairing and connection loss stop capture.

Unity 0.1.49 puts nine groups directly on the first page: Overview, Files and clipboard, Devices, Media, Screen sharing, Remote control, Notifications and calls, Features, and General. Media and screen permissions sit with their actions. Remote keyboard and touch can use approved Shizuku access without changing the phone keyboard or accessibility settings. Standard text and bounded taps/swipes use fixed Android input commands; Unicode and literal `%s` text use the Unity keyboard with a focused text field. Start Shizuku again after reboot and allow Unity; each feature retains its own opt-in.

The original historical signing key is unavailable. At the user's direction, this original-package build uses the retained persistent development key (public SHA-256 `cea4fb2b54c411ddacdd609b57ccb33207796fa5e104dce62628334d38bb7b57`). Its private copy lives outside the repository at `~/.local/share/unity-build/signing/unity.keystore`. It cannot update an existing original installation signed by the older `7d8b…e19c` key in place. Existing Android installations and their data have been left untouched. Preview/Preview Next remain optional build variants, with their existing identities.

Unity saves up to eight computers with separate pinned identities and Bluetooth/LAN links. Phone status reaches all connected computers; outgoing transfers and media controls use the selected computer. The Fedora install preserves existing pairing data.

Preview **0.1.39** fixes the scrcpy startup channel count: one video channel plus one optional control channel. This prevents a working session from being closed by a later, invalid extra-channel timeout.

Preview **0.1.38** routes **Sharing → Share phone screen** through scrcpy and adds one-attempt credential unlock through Shizuku. Configure the credential locally in Unity Linux’s desktop keyring; Android never saves it. See [setup and limitations](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/scrcpy.md).

Preview **0.1.37** bundles official scrcpy **5.0.1** for [phone mirroring and
keyboard/mouse/touchpad control from Unity Linux](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/scrcpy.md).
Enable **Phone screen and control (scrcpy)** and allow Unity in Shizuku. A
separate **Wake and unlock phone** switch allows keyguard-dismiss attempts;
Android still enforces secure unlock credentials.

Companion **0.1.36** adds [direct phone-hotspot routing](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/direct-hotspot.md): keep Bluetooth connected, join your phone's hotspot from the laptop, and use Unity's local features without a router. Matching Linux updates restore address discovery and retire stale router-side LAN sessions.

Companion **0.1.35** adds opt-in [phone connectivity reports](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/connectivity.md) for the new desktop Connectivity tab. Enable **Features → Phone connectivity**, allow Nearby devices, and configure Samsung `UNITY_HOTSPOT_ON` / `UNITY_HOTSPOT_OFF` and device-specific disconnect routines. Device names, addresses and connected profiles are sent to your paired computer; switches follow the phone's reported state.

Companion **0.1.34** adds an opt-in [Samsung Routines bridge](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/samsung-routines.md): fixed notification keywords for Mobile Hotspot on/off and disconnecting the Bluetooth device selected in your Samsung routine. Set up the three routines in **Features → Samsung Routines** and update the desktop app. Unity reports trigger submission; Samsung performs the action.

Preview **0.1.31** selects the best available phone media cover across embedded images, image URIs, provider thumbnails and notification artwork, preserving up to 1024 pixels. Update Linux too for phone playback in desktop Now Playing, with native play/pause/skip/seek/phone-volume controls, and original photo/video dragging from the desktop gallery. See [media synchronization](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/media-sync.md) and [gallery dragging](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/gallery.md).

Preview **0.1.30** remembers public/private Wi-Fi choices across reconnects and restarts, with Android's Wi-Fi name permission. Received file notifications now open supported viewers directly with read-only access and retain a visible fallback if an item cannot open. See [network privacy](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/public-wifi.md) and [received items](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/received-items.md).

Preview **0.1.29** fixes fingerprint notifications opening Unity without the approval page. Notifications now open the exact request directly, pending requests can be reopened from **Features → Review fingerprint request**, and expiry/biometric errors stay visible. Update over the existing Preview app to keep the enrolled credential.

Preview **0.1.28** publishes laptop playback as native Android media controls: Now playing, lock screen, Quick Settings and media keys, with play/pause, previous/next, seeking and laptop volume where supported. Media covers now preserve up to 1024 pixels and use original image sources. Install the matching Linux build for full-quality artwork in both directions; see [media synchronization](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/media-sync.md).

The companion uses Adwaita-inspired styling for connection/setup, fingerprint approval, dialogs, media controls and screen sharing. Calling screens and contact/history management belong to the separate Unity Phone app.

Preview **0.1.26** adds **Features → Laptop fingerprint approval** and credential export for [Linux PAM/sudo/login setup](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/phone-authentication.md). Each approval uses a hardware-backed strong-biometric signing operation, with password fallback on the laptop.

This directory contains the native Kotlin companion: its connection service, feature handlers, permission flows, Adwaita-inspired Android interface, and tests. It connects to the independent [Unity Linux daemon](https://github.com/MukhilDharan5/Unity_Linux/blob/main/README.md) over concurrent authenticated Wi-Fi / LAN and Bluetooth sessions. Android and Linux have separate builds and release artifacts.

Preview **0.1.25** fixes campus/public Wi-Fi: private address refresh over Bluetooth, campus IPv4/IPv6 support, a compatible LAN port and explicit Wi-Fi socket routing when mobile data is the default. All device data uses pinned TLS 1.3 on every network. Unknown Wi-Fi trust prompts for Public/shared or Private; plaintext discovery is removed. See [network behavior and setup](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/public-wifi.md).

The dedicated **Unity Gallery** Linux app uses the companion’s lightweight paginated photo/video listing and selected-item metadata API. Available EXIF/video/MediaStore information is read only when opening an item. The Linux daemon stores viewing originals temporarily; Download persists and Copy uses temporary clipboard storage. Enable photo/video access and File transfer, and update Linux and Android together. See [gallery behavior](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/gallery.md).

## Build

From `Unity_Android/`:

```sh
source scripts/env.sh
./scripts/build.sh
```

The build runs Android unit/UI tests and lint, then copies `dist/Unity-Preview-debug.apk` and a versioned filename with a checksum and manifest. It requires JDK 21, Gradle 9.6.0, and Android SDK platform/build-tools 37. The debug APK supports Android API 29 or later. See the [build guide](docs/build.md) for the required persistent signing key and validation details.

**Unity Preview** installs alongside the original Unity app, preserving its data when the original signing key is unavailable. Disconnect the original app, then pair Preview once: on the same local network, enter your computer's address and the verified full TLS certificate fingerprint shown by `unityctl discover`. Explicitly approve the pairing request on Linux. Only enable sensitive features and Android permissions you want to use. Later Preview updates preserve its pairing through the same package and pinned signing key. Original-package builds require the original key; see the [build guide](docs/build.md).

- [Interface and screenshots](docs/ui.md)
- [Build and test guide](docs/build.md)
- [Linux wire protocol](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/protocol.md)
- [Security and Android permissions](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/security.md)
- [Feature support matrix](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/features.md)

Enable **Features → Media → Laptop audio on phone**, then select routing from the Linux Media page. Companion 0.1.3 supports encrypted low-latency PCM playback without microphone or notification-listener permission. See [audio routing](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/audio-routing.md).

Companion 0.1.4 adds **Remote device locking** and **Screen sharing** in Features → Remote control. Use **Overview → Lock computer** and **Sharing → Share phone screen / View computer screen**. Activate phone locking through Android’s device-admin dialog to allow Linux to lock the phone. Each screen capture asks for local OS approval. See [setup and validation](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/screen-and-lock.md).

Companion 0.1.8 defaults to **Settings → Connection method → Bluetooth + Wi-Fi / LAN**. Verify the desktop TLS fingerprint. With 0.1.25 and the matching Linux build, a paired Bluetooth link learns the current LAN addresses automatically; a manual address remains optional in combined mode. Bluetooth carries controls and small updates; Wi-Fi / LAN carries files, photos, audio and screens. Both links stay connected, heartbeat and reconnect independently; new tasks fall back to the remaining link. Single-transport modes remain available. See [Bluetooth setup](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/bluetooth.md) and its physical-device validation limits.

Companion 0.1.9 adds native received-file, link and text notifications with actions to open the original item directly. Shared text also offers Copy text. Allow alerts from **Features → Notifications → Received file, link and text alerts**. Update Linux too for notifications in both directions. See [received-item behavior and validation](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/received-items.md).

Calling now uses the separate **Unity Phone** app exclusively. Unity Companion has no dialer role, InCallService, call screen, direct dialing, contacts query or call-log query. Enable Call management and/or Call status sharing in Unity, choose Unity Phone as the default Phone app, and enable **Allow companion access** in Unity Phone. Unity forwards authenticated IPC commands and its full snapshots/events over the existing paired-device transports. See [the relay contract](docs/phone-relay.md). Bluetooth HFP audio on the computer remains a separate audio path; Unity Phone controls eligible phone audio endpoints. SMS remains implemented in the companion.

Companion 0.1.13 adds [phone control of the shared laptop screen](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/screen-and-lock.md), an Android keyboard toggle, and a laptop-display-off option in both apps. The panel restores when sharing ends or its connection is lost; KDE unattended startup and panel power-off/restoration were checked on the real desktop; phone gestures and end-to-end latency still need physical-device validation.

Companion 0.1.14 adds [laptop push alerts for phone notifications and incoming SMS](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/phone-notifications.md). Notification-list snapshots and SMS history stay quiet on reconnect. Enable mirroring/listener access and SMS in Features; update Linux as well. Desktop alert clicks open the matching Unity page.

The KDE desktop update supports [starting directly from the phone](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/screen-and-lock.md#starting-entirely-from-the-phone-on-kde) with companion 0.1.13. Enable the dedicated unattended permission once; screen-off now powers down the laptop panel while a temporary mirror keeps phone control working.

Companion **0.1.15** adds [laptop and phone media players](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/media-sync.md) in **Overview → Media players**. Select an app on either device and control it directly. Native origins, session IDs, quiet metadata and bounded replay histories prevent feedback loops and repeated track skips. Update Linux too.

Companion **0.1.16** adds [device volume](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/device-volume.md): laptop output and phone music sliders and mute buttons in **Overview → Media players**. Enable **Media and sound controls** and update Linux. Volume works independently of active media players and listener access.

Companion **0.1.17** fixes laptop-audio playback under packet gaps and temporary phone audio interruptions, requests low-latency Wi-Fi while streaming, and reports playback failures on both devices. Install the matching Linux update. If playback is silent, raise **Phone media volume** in Device volume; streaming preserves your volume settings.

Companion **0.1.18** fixes Find phone: an audible bundled alarm, phone-speaker playback, a 30-second timeout, Stop ringing in the notification, and restoration of the previous alarm volume. Do Not Disturb can still block alarms; failures are reported instead of silent success.

Companion **0.1.22** supports [audio in both directions](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/audio-routing.md) with the matching Linux update. Choose Automatic, Wi-Fi stereo or Bluetooth mono from Linux Media while both links stay connected. Phone-to-laptop media audio requires Android recording permission and fresh capture approval; apps can block capture. Laptop playback also fixes foreground-service ordering before requesting audio focus. The build produces `dist/Unity-Preview-0.1.22-debug.apk`.

Companion **0.1.23** adds a landscape/portrait Rotate button and sensor rotation to the computer-screen viewer, preserving the live stream across rotation. **Use phone as main display** now requests a real virtual monitor on the updated Linux daemon; GNOME/KDE make it primary and disable the built-in laptop output instead of dimming its backlight. See [screen sharing and restoration](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/screen-and-lock.md).

Companion **0.1.24** adds **Sharing → Use phone as extended display**. With the matching Linux update, the phone is a second monitor to the right of the desktop while the laptop display stays active. Landscape/portrait rotation remains available. See [extended-display setup](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/screen-and-lock.md#phone-as-an-extended-display).

Companion **0.1.33** adds [automatic clipboard text sync](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/clipboard-sync.md). Received text is applied immediately. For sending from other apps without changing keyboards, start Shizuku and allow Unity under **Sharing → Background clipboard access**. Non-root Shizuku must be restarted after a phone reboot.

Enable **Features → Media → Phone camera / Phone microphone** to share sensors as native Linux laptop input devices. Start from Linux Media, approve on the phone, then select **Unity Phone Camera** or **Unity Phone Microphone** in other laptop apps. Sharing continues with Unity’s window closed. See [setup and validation limits](https://github.com/MukhilDharan5/Unity_Linux/blob/main/docs/phone-inputs.md).

## Relationship to other Unity projects

The Android companion handles device discovery, pairing, permissions and transport for [Unity Linux](https://github.com/MukhilDharan5/Unity_Linux) and [Unity Windows](https://github.com/MukhilDharan5/Unity_Windows). [Unity Phone](https://github.com/MukhilDharan5/Unity_Phone) owns calls and contacts, and [Unity Messages](https://github.com/MukhilDharan5/Unity_Messages) owns SMS; the companion connects to their approved services. [Unity Gallery](https://github.com/MukhilDharan5/Unity_Gallery) and [Unity WellBeing](https://github.com/MukhilDharan5/Unity_WellBeing) use supported Linux and Android features. See the [Unity hub](https://github.com/MukhilDharan5/Unity) for the full project map.
