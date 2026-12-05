# Contributing to OpenTenda

Thanks for helping improve OpenTenda. Please keep changes testable and conservative: this app sends commands to a router with administrative privileges.

## Development setup

- JDK 17
- Android Studio with Android SDK 35
- Gradle 8.9
- Android device or emulator for UI work; actual Tenda hardware is required to validate firmware behavior

Run:

    gradle wrapper --gradle-version 8.9
    ./gradlew test assembleDebug lintDebug

## Router safety

- Never add a direct write to `/dev/mtd*`.
- Never add or invoke firmware flashing or upgrade utilities.
- Treat `cfm set`, `cfm commit`, apply/reload commands, persistence and key meanings as unverified until tested.
- Never assume the numeric meaning of `sys.role`.
- Never log passwords, tokens, full config dumps or unredacted command output.
- Keep secrets out of test fixtures and bug reports.
- Risky operations need a diff preview, full backup, read-back verification and clear rollback path.
- Changes to mesh ID or mesh credentials must be designed as coordinated all-node operations.
- Do not silently downgrade an unknown key's risk.

## Code guidelines

- Kotlin, coroutines and Flow for asynchronous work.
- Keep transport separate from UI and persistence.
- Each router gets one serialized Telnet client.
- Prefer small pure parsers and unit tests for firmware output.
- Make parsers defensive and preserve the original raw value if a structure is malformed.
- Keep router-specific behavior configurable and surface test evidence in the UI.
- No analytics, advertising, cloud dependencies or external telemetry.

## Pull requests

Include a short problem statement, implementation summary, safety impact, tests run and any hardware/firmware version used. Do not describe a feature as working on MW5G unless it has been tested on that hardware and firmware.

## Security reports

Do not open a public issue containing router credentials, config dumps, serial numbers or private LAN details. Report security issues privately to the repository maintainer.
