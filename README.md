# OpenTenda

OpenTenda is an unofficial, open-source Android app for administering Tenda mesh nodes over their local Telnet shell. The initial target is Tenda MW5G v1 hardware using Realtek RTL8197F, BusyBox ash and the firmware's `cfm` configuration utility.

**This project is experimental.** It is not affiliated with or endorsed by Tenda. Router commands and key meanings vary by firmware. Incorrect changes can disconnect clients or make a node unreachable. Keep a wired recovery route or a known reset procedure.

## Current implementation

- Kotlin, Jetpack Compose, Material 3 dynamic color, MVVM-style state holder.
- Room persistence for node records, encrypted backups, boot profiles and key annotations.
- Android Keystore-backed encryption for backup content and EncryptedSharedPreferences for Telnet passwords.
- Raw TCP Telnet client with IAC option refusal, login prompts, serialized commands, marker-based output framing, timeout and reconnect handling.
- `cfm get` parser, dynamic key type inference, secret-key discovery, defensive list parsers and main-node evidence scoring.
- Dashboard, schema-driven categorized advanced key editor (toggle/select/range-checked number/structured fields), masked credential listing, console and diagnostics.
- LAN TCP/23 discovery, manual main-node designation and 10-second `/proc/net/dev` interface/route/bridge monitoring.
- Multi-node two-phase apply: preflight snapshots on every node, satellite-first staging, per-key read-back verification, commit/reload only after all nodes verify, and automatic best-effort rollback on any failure.
- Single-node writes use the same verified transaction/rollback engine. Encrypted pre-change backups can be restored with another pre-restore snapshot.
- Reboot-and-recover reconnects for up to three minutes while the app remains running, reloads configuration, replays explicitly saved volatile commands and verifies armed persistence checks. Background recovery after the Android process is force-stopped is not claimed.
- Biometric/device-credential protected secret reveal and Android Keystore-backed encrypted backup/credential storage.
- GitHub Actions debug APK build/test/lint and tag release workflow.

The multi-node coordinator is best-effort rather than a router-supported distributed transaction: if a node loses power or connectivity during rollback, inspect every node and use its encrypted pre-operation backup. Interface paths and firmware command templates are device-dependent. Some advanced operations remain research items, not proven firmware behaviors. The source and UI intentionally label unknown `cfm set` syntax, commit/apply commands, persistence, `sys.role` mapping and boot hooks as unverified. Read [docs/KEYS.md](docs/KEYS.md).

## Requirements

- Android 8.0 / API 26 or newer.
- Phone connected to the same LAN as the Tenda nodes.
- Telnet enabled on the node, its LAN IP address, username and password.
- Android Studio with JDK 17 for local development.

The app does not require phone root. It does not use a router web server or cloud service. It does not include analytics or advertising. Commands and data transfer are limited to the configured local router IPs.

## Build and install

The repository uses Gradle Kotlin DSL and a version catalog. GitHub Actions installs Gradle 8.9 and generates the wrapper before running the build.

```sh
gradle wrapper --gradle-version 8.9
chmod +x ./gradlew
./gradlew test assembleDebug lintDebug
```

Install the debug APK:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The CI workflow runs the same test, assemble and lint tasks and uploads the debug APK as an artifact.

## First connection

1. Put the phone on the Tenda LAN (not a guest network isolated from router management).
2. Add a node with its LAN IP, Telnet username and Telnet password.
3. Select the node and wait for status/config loading.
4. Open **Setup** and run **Detect syntax**. Inspect both `cfm` and `cfm --help` output before choosing command templates.
5. The default set template is `cfm set {k} {v}`; the default commit command is `cfm commit`. These are hypotheses from the prototype, not guarantees. Verify the syntax and explicitly save the verified templates for each node in Setup. Configuration writes remain disabled until this is done.
6. Make one low-risk change first. Review the diff, save, and confirm the per-key read-back result.
7. Test reload commands individually. Candidate commands are displayed as unverified.
8. Back up before risky changes. A full config backup may contain Wi-Fi, WAN, VPN and service passwords.

## Credentials and backups

Passwords are stored using Android Keystore-backed encrypted storage. Backup configuration blobs are also encrypted locally before being stored in Room. They still contain sensitive router configuration after decryption; do not export or share them publicly.

Secrets are masked by default. The current prototype includes the reveal control, but biometric/device-credential enforcement and the complete authentication session gate remain incomplete and must be implemented before treating the credential screen as production-safe. Do not expose secrets on a shared or unlocked device.

Android app data backup is disabled in the manifest. The app does not upload data to a service.

## Safety restrictions

- Never write directly to `/dev/mtd*`.
- Never run `flash`, `flash_erase`, `mpp_upgrade`, `tendaupload`, or any firmware-upgrade tool.
- The app must not modify the read-only squashfs root filesystem.
- The experimental persistence feature is not a confirmed boot-hook mechanism. Do not enable a candidate hook without verifying it after reboot.
- A `cfm commit` is the only expected route that may internally update persistent configuration storage; its implementation and side effects belong to the router firmware.
- Mesh identity and mesh credentials are dangerous shared settings. They must only be changed on all nodes as one planned operation.
- Avoid changing `sys.role` or `sys.mode`; values are evidence for topology discovery, not user-editable settings.
- Do not disable mesh radios when trying to disable client Wi-Fi.

## Main node detection

The scorer combines gateway, DHCP process, WAN, bridge priority, wired mesh peer and route-hop evidence. It does not assume any numeric `sys.role` value means "main". Compare nodes and confirm the role mapping manually. A manual override should take precedence over a heuristic score.

## GitHub Actions releases

Pushes to `main` and `implement/opentenda-android`, and pull requests targeting `main`, run JDK 17, Gradle tests, debug assembly and lint. The workflow uploads the debug APK as `opentenda-debug-apk`. The debug APK is uploaded as a workflow artifact.

Pushing a tag like `v0.1.0` additionally builds a release APK and publishes a GitHub Release. Release signing is optional. To sign releases, add all four repository Actions secrets:

- `KEYSTORE_BASE64`: Base64-encoded JKS/PKCS12 keystore file.
- `KEYSTORE_PASSWORD`: keystore password.
- `KEY_ALIAS`: signing key alias.
- `KEY_PASSWORD`: signing key password.

If any secret is missing, CI explicitly logs that signing is skipped and creates an unsigned release APK. Protect these secrets and restrict repository access.

## Development

See [CONTRIBUTING.md](CONTRIBUTING.md). Unit tests cover config parsing, observed list encodings, heuristic scoring and the local fake-Telnet protocol server.

## License

GNU General Public License v3.0. See [LICENSE](LICENSE).