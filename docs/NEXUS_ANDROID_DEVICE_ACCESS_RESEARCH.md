# NEXUS Android Device Access — Technical Research and Implementation Blueprint

**Research date:** 2026-12-05  
**Target branch:** `nexus/genesis-foundation`  
**Inspected baseline:** `e544dc2dac7da0b98f81169c26cf28ef4a69e007`  
**Scope:** owner-operated NEXUS installation; local AI as the device agent; Android-native, Shizuku/ADB, Root and optional Device Owner/system-image paths.

## Executive conclusion

The APK is installed by Android's Package Installer, but that does **not** make the installed app a system app, grant it the installer's identity, or give it root. Package Manager verifies the APK signature and installs it under the app's own UID and sandbox. The APK can declare permissions and special-access flows, but the OS decides which are grantable and when.

The correct NEXUS architecture is a **multi-transport device-control runtime** prepared in the APK and activated during first-run setup:

1. Native Android APIs and user-granted runtime/special permissions.
2. Accessibility for visible UI-tree inspection and user-approved gestures.
3. Shizuku for a user-authorized ADB/shell-identity Binder service.
4. Direct Root transport when a real root manager grants `su`.
5. Optional Device Owner / DPC provisioning for a fully managed device.
6. Optional OEM/AOSP system-image integration for a true privileged/system build.

No single APK can silently grant itself all of these. The setup flow must detect which routes are available and activate them through their supported system procedures.

## Verified Android privilege boundaries

### 1. Ordinary APK installation

- Android's Package Manager verifies the APK certificate and assigns the package an app identity/UID and sandbox.
- Manifest declarations are requests, not universal grants. Dangerous runtime permissions and special app access still require the appropriate system flow.
- Signing with a developer key does not make an APK platform-signed. Platform/signature permissions are restricted to apps signed by the platform certificate or otherwise explicitly allowed by the OS/OEM.
- Therefore, embedding more `uses-permission` declarations in the APK cannot turn it into root or a privileged system package.

Sources:
- AOSP app security: https://source.android.com/docs/security/overview/app-security
- AOSP signing best practices: https://source.android.com/docs/security/best-practices/app
- Android permission model: https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/permission/Permissions.md

### 2. System / privileged app route

A privileged app is installed in a system-image `priv-app` location (for modern Android, an appropriate `/system`, `/product`, or `/vendor` partition) and its privileged permissions must be allowlisted in the matching partition's `etc/permissions/privapp-permissions-*.xml`. Platform-signature permissions also depend on platform signing / OEM configuration. Android 15 adds explicit allowlisting rules for platform-signed non-system apps.

This requires an OEM/AOSP image integration, a compatible signing chain, and a correctly built permission allowlist. It is **not** something an installed APK can do to itself. Do not ship a public platform signing key or claim that a normal APK can self-promote.

Sources:
- AOSP privileged permission allowlist: https://source.android.com/docs/core/permissions/perms-allowlist
- AOSP signature permission allowlist: https://source.android.com/docs/core/permissions/signature-permission-allowlist

### 3. Device Owner / DPC route

A Device Policy Controller can manage a fully managed device and use device-policy APIs that ordinary apps do not have. Official Android provisioning is a setup-time operation (typically after factory reset / during out-of-box setup); Android's documentation describes fully managed devices as organization-owned and warns that the device is managed by the organization. Device Owner is **not root** and does not unlock arbitrary private app data or every system API.

There is an important advanced path worth evaluating for NEXUS: OwnDroid documents activating Device Owner through Shizuku, Dhizuku, Root, or the ADB shell command `dpm set-device-owner`. Its README also documents preconditions and OEM-specific failures (accounts already present, multiple users/profiles, existing Device Owner, MIUI/HyperOS security settings, ColorOS provisioning checks, Samsung user limits). This is a community-used management path, not a guarantee that every phone/ROM accepts post-setup activation. It may require removing accounts or profiles and can change system management behavior. It must be an explicit, reversible-by-design owner choice, never an automatic install-time step. A device can have only one Device Owner.

A NEXUS DPC mode is therefore a realistic **optional management tier** to prototype on the actual target phone, especially for app install/uninstall and permission management. It is not a substitute for Root and must not be advertised as unrestricted access.

Sources:
- Android device management overview: https://source.android.com/docs/devices/admin
- Android Enterprise provisioning: https://source.android.com/docs/devices/admin/provision
- Test DPC reference: https://github.com/googlesamples/android-testdpc
- OwnDroid source and activation methods: https://github.com/BinTianqi/OwnDroid
- OwnDroid 4PDA discussion: https://4pda.to/forum/index.php?showtopic=1091592


### 4. Shizuku / ADB route

Shizuku is already integrated in the current NEXUS app as an API/provider dependency. It lets an app call selected system APIs through a process started with ADB or Root identity. On a non-rooted device, the user must install Shizuku and start its service; Android 11+ supports starting it through Wireless Debugging on-device. The service must be restarted after reboot on the non-root path. The app must receive Shizuku's own per-app permission.

ADB identity is normally UID 2000, not UID 0. Its privileges are limited and vary by Android version and OEM; it cannot access every app-private directory or perform every root-only operation. A Shizuku connection is not proof of root.

Sources:
- Shizuku project and limitations: https://github.com/RikkaApps/Shizuku
- Shizuku API setup requirements: https://github.com/RikkaApps/Shizuku-API
- 4PDA Shizuku discussion: https://4pda.to/forum/index.php?showtopic=965133
- 4PDA discussion of ADB permission restrictions: https://4pda.to/forum/index.php?showtopic=965133&st=540

### 5. Root route

If the owner has already rooted the device (for example, through a supported root manager), NEXUS can request `su` and verify UID 0. The root manager controls the grant. An APK cannot install or manufacture root privileges by declaring a permission.

NEXUS must continue to use typed, allowlisted operations rather than passing model-generated shell strings to `su`. This is a deliberate execution boundary, not a limitation of the user's chosen access level.

### 6. What common app-management tools demonstrate

- Universal Installer is a concrete implementation reference with Package Installer, Shizuku and Root install backends, plus silent install/uninstall, split APK support, package inspection and app management. Its installation guide explicitly says the default Package Installer path shows Android confirmation; Shizuku requires a running server and Root requires an already rooted device. This directly validates the multi-backend architecture proposed for NEXUS.
- OwnDroid documents Device Owner management including app install/uninstall, permission grant/revoke, app hiding/suspension, user restrictions, camera and screenshot policies. It also documents Shizuku/Root/ADB activation and real OEM/precondition failures.
- 4PDA Shizuku discussion explicitly distinguishes Shizuku's ADB bridge from root and notes that an app cannot be made a system app without root/system-image access.

References:
- Universal Installer source: https://github.com/pass-with-high-score/universal-installer
- Universal Installer install-mode guide: https://universal-installer.pwhs.app/guide
- Universal Installer (4PDA): https://4pda.to/forum/index.php?showtopic=1122687
- OwnDroid source: https://github.com/BinTianqi/OwnDroid
- OwnDroid (4PDA): https://4pda.to/forum/index.php?showtopic=1091592
- Shizuku discussion: https://4pda.to/forum/index.php?showtopic=965133&st=2220

License note: Universal Installer and OwnDroid are GPL-3.0 projects. Their architecture and public APIs can be studied, but copying code into NEXUS requires a deliberate license-compatibility decision and preservation of applicable notices/source obligations. Do not copy code blindly.

## Findings in the current NEXUS branch

Inspected files at baseline commit `e544dc2...`:

- `app/build.gradle.kts`: Shizuku API and provider are already dependencies.
- `AndroidManifest.xml`: declares `REQUEST_INSTALL_PACKAGES`, `MANAGE_EXTERNAL_STORAGE`, Accessibility service, and `ShizukuProvider`; it does not declare Camera permission. A Shizuku provider is an app-side integration point, not the Shizuku server/manager itself.
- `ShizukuTransport.kt`: checks installed app, live Binder, API compatibility and NEXUS permission; starts a fixed-command UserService.
- `NexusPrivilegedService.kt` / `RootShellExecutor.kt`: accept only IDs from a fixed enum; there is no model-supplied arbitrary shell.
- `RootAccessProbe.kt`: checks for a real `su` grant and UID 0.
- `DeviceCoreScreen.kt`: exposes Shizuku status/permission request, Accessibility status and manual Root probe.
- `DeviceCapabilityInspector.kt`: derives capabilities from current grants and live transports.
- `NexusDeviceToolRuntime.kt`: one app-scoped registry/gateway shared by NEX, Voice and Council.
- `AgentToolCallProtocol.kt`: model proposals are limited to currently registered typed tools.

Current registered device tools include diagnostics, privileged process/device diagnostics, screen read/tap, screen capture, public system-setting read/open and GitHub tools. There is not yet a complete camera/flashlight controller, app install/uninstall manager, general file manager or full system-settings controller. Package-management and privileged-filesystem capability rows are deliberately marked degraded rather than falsely advertised as implemented.

## Implementation plan

### Phase A — APK bootstrap and capability inventory

- Keep all supported adapters and manifest declarations in the APK.
- Add a first-run **Access Setup** flow that checks the Android version, hardware features, runtime grants, special app access, Accessibility state, Shizuku Binder/permission, Root UID, and Device Owner status.
- Present one coherent Device Core activation screen with separate actions: grant standard permissions, enable Accessibility, install/open Shizuku, start/restart Shizuku, grant NEXUS Shizuku permission, check Root, and optionally read Device Owner provisioning instructions.
- Recheck capabilities after every return from Settings / Shizuku and after app resume. Never infer a grant from the user tapping a button.
- Clearly label the actual identity of each transport: app UID, ADB shell UID 2000, or Root UID 0.

### Phase B — Native hardware and user-level control

Implement typed tools through public Android APIs:
- `hardware.flashlight.set` via `CameraManager.setTorchMode` with Camera permission and a torch-state callback.
- Camera capture / preview through CameraX or Camera2, with explicit camera/microphone permission and foreground/privacy behavior.
- App launch and app metadata through public package APIs.
- File access through Storage Access Framework; optional `MANAGE_EXTERNAL_STORAGE` only through the system Special App Access page.
- Package installation via PackageInstaller sessions / system confirmation. Declare `REQUEST_INSTALL_PACKAGES` and check `canRequestPackageInstalls()`.
- Uninstall via the documented user-confirmed package flow for ordinary apps.

Sources:
- CameraManager torch API: https://developer.android.com/reference/android/hardware/camera2/CameraManager
- PackageInstaller: https://developer.android.com/reference/android/content/pm/PackageInstaller
- Manage all files: https://developer.android.com/training/data-storage/manage-all-files

### Phase C — Shizuku adapter expansion

- Add explicit Shizuku install/open/help actions and a guided Wireless Debugging start procedure; the Shizuku server remains a separately installed/started component.
- Add Shizuku permission-result listeners and recheck Binder/permission on resume.
- Add typed package operations (install/uninstall/enable/disable/list) and supported settings operations through validated parameters / framework APIs. No shell text from model output.
- Test on each target Android/OEM combination; ADB shell privileges are not uniform.

### Phase D — Root adapter expansion

- Keep root optional and explicit; verify UID 0 and live grant before every root operation.
- Add typed package/file/system controllers using fixed command IDs or structured APIs with strict validation, bounded execution, audit and postcondition checks.
- Do not let a language model compose arbitrary shell commands.

### Phase E — Optional Device Owner / system-image build

- Provide a separate opt-in Device Owner provisioning guide and dedicated DPC receiver only if the owner accepts the factory-reset/setup implications.
- For a true system/privileged build, create an AOSP/OEM integration target with partition placement, platform signing handled by the device owner/OEM, and the required permission allowlist. This is a separate distribution target from the ordinary APK.

### Phase F — End-to-end proof

Each tool must be tested on a physical Android device, not merely compiled:
1. Ask local NEX to turn the flashlight on/off and verify the actual torch callback.
2. Ask it to open the camera and take a photo; verify the saved media item.
3. Install a harmless test APK through the supported install path and verify package presence.
4. Uninstall that test package through the supported uninstall path and verify package absence.
5. Read/write a user-selected file and verify bytes.
6. Repeat with Standard, Shizuku and Root transports where available.
7. Revoke a permission / stop Shizuku / revoke Root and prove the runtime immediately stops advertising that capability.
8. Verify audit records and postconditions.

## Product decision

NEXUS should expose a single **Extended Access Setup** entry point, but it must be an orchestrator of real OS-granted paths, not a fake “grant all” switch. It should activate everything the owner can legitimately enable on that device, identify the remaining setup actions, and report exact effective capabilities.

The local model should be able to request device actions through the shared Agent Runtime. Transport selection, permissions, action policy, owner approvals, execution and verification remain host-controlled. This preserves the user's goal of a powerful personal device agent without making false claims about APK-level privilege escalation.
