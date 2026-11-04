# Unity Phone relay

Unity Phone is the sole owner of cellular calls, the Phone role, in-call UI, contacts and call history. Unity Companion relays its authenticated local AIDL API over Unity's existing certificate-pinned computer connections. The companion no longer implements an InCallService, PhoneCallActivity, DialerActivity, direct Telecom call commands, call-state broadcasts, or Contacts/CallLog queries. CALL_PHONE, READ_CONTACTS, READ_CALL_LOG and USE_FULL_SCREEN_INTENT were removed. READ_PHONE_STATE remains for network/SIM status and SMS setup.

## Setup

1. Install Unity Phone and choose it as the default Phone app. Grant its desired contacts/history/phone permissions.
2. Enable **Unity Phone → Settings → Allow companion access**.
3. Install the updated companion with its existing signing identity. In Unity Features, enable Call management and/or Call status from Unity Phone.
4. Connect your paired computer. After changing Phone consent, use **Refresh Unity Phone connection** or reconnect the computer to register a fresh listener.

The companion never asks to become the default dialer. Missing Phone installation, wrong role, signature mismatch, revoked consent and Binder disconnection fail closed; there is no direct-call/provider fallback. Phone keeps working independently of the companion and computer.

## Transport contract

The existing `call_control` feature retains `calls`, `muted`, `route`, `routes` and `backend=android_telecom`, so Linux and Windows retain their existing controls. `source=unity_phone` identifies the owner. Each legacy call ID is 32 hexadecimal characters; commands map it back to the exact ID in a fresh Unity Phone snapshot. Unknown/stale or ambiguous calls are rejected instead of guessing.

Each update also includes:

- `integration_state`: connecting, connected, disabled, disconnected or unavailable.
- `phone_state`: the complete primitive Phone call-state snapshot, including all parent/child calls, direction, capabilities, SIM labels, timestamps, available/current audio endpoints, mute, add-call ability and errors.
- `phone_event` when handling a callback: the original versioned event, sequence, timestamp and event data from Phone. This includes call lifecycle, audio/mute, contact changes and call-log invalidations.
- `resynchronized=true` for a fresh connection, explicit refresh, sequence gap or local queue overflow.

Contacts/search/history commands query Phone's providers through IPC. The response keeps the legacy page fields plus `phone_page`, preserving the full Phone response and pagination cursor. These are on-demand reads; contact/history invalidations tell clients when to refresh. No private provider database is duplicated in Unity.

The optional `call_notifications` feature derives ringing/offhook/idle from the same listener. Enabling notifications alone does not enable call control or relay contact/history events. Existing feature opt-ins, computer authentication and encrypted transports remain enforced.

## Lifetime and delivery

Binder callbacks enqueue work on a bounded serial worker. Call handling in Phone never waits for network delivery. Initial registration/reconnect fetches a current snapshot; callbacks refresh it and forward their original event envelope. Consent revocation/disconnection clear cached private state. Stopping the feature closes its listener, and generation checks discard callbacks from an old connection. The bridge performs no periodic polling.

Events are transient, not an offline audit log. The Phone process and relay queues are bounded, and an unavailable/full network queue can drop updates. Sequence numbers and fresh snapshots support recovery; clients must refresh after a gap or reconnect. “Everything happening” means the documented call/provider state and IPC events, not screen taps, raw cellular audio, recordings or unrestricted provider access. Phone remains authoritative and enforces emergency/service-code and capability checks.

Bluetooth computer call audio remains in the existing desktop HFP/audio layer. The companion only forwards route requests to Telecom-eligible endpoints through Unity Phone; it does not capture cellular call audio.

## Verification

PhoneRelayTest covers removed permissions/components, complete metadata and compatible identities, command delegation, ordered events, sequence-gap resynchronization, revocation/disconnection cleanup, disabled/missing-Phone behavior and framed paired-device transport. Build/test results for the delivered variant are recorded in `phone-relay-validation.json`. Real phone-to-computer Binder/network/audio acceptance still requires the physical devices.

The earlier 0.1.41 Preview Next build passed 165 tests each in Debug and Preview Next (330 executions), with no failures or skips; both lint runs had zero errors and 14 warnings. The nine relay regressions include framed-network command/event delivery and in-flight-stop cleanup. The Preview Next APK retained the existing approved signer, and APK signature, permission removal and ZIP 16 KiB alignment checks passed.

## Original Unity application

The current delivery is Unity 0.1.42 with the original `org.unityconnect.companion` package and plain Unity label. It uses the user-approved retained development key, not a recovered historical key. Unity Phone 1.0.1 accepts this package/key pair and also keeps the historical pair trusted. Existing Android applications are not removed or cleared. The Fedora desktop update preserves its pairing store and consumes the same Phone state/event envelope. See build.md for the signing distinction and the current validation record.

Original-package validation: Unity 0.1.42 passed all 165 tests, with zero lint errors. The APK has label Unity, package org.unityconnect.companion and version code 43. Unity Phone 1.0.1 passed its 42-test trust/call suite. No Android installation or data was removed.

## Manual audio choices and media output (Unity 0.1.44 / Phone 1.1.1)

Call snapshots carry Phone's `audioSelectionVersion` and `bluetoothAddress` so Linux can cancel pending computer-audio setup after another user choice. Call observation callbacks do not reapply routes. Normal music/video output is a separate Media-page control backed by the narrow existing Shizuku user-service interface. The helper uses the shell package context with a non-null application context and verifies shell media-routing permissions. Queries and snapshots never change routing; only **Use output** issues one transfer, and calls disable it. No new generic command execution interface or call ownership was added.

Current validation: Unity 0.1.44 passed 170 unit tests and lint with zero errors (17 warnings). Unity Phone 1.1.1 passed 43 unit tests. Both APKs were installed in place on the Samsung phone and their installed hashes matched the build artifacts. Unity pairing, application identities and the default Phone role were preserved. Normal-media output query and explicit confirmation of the current output passed through the real Unity/Shizuku path. A live cellular call and alternate-headset switch were not placed for this check.
