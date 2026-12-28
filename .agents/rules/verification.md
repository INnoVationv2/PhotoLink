## Verification (Done-Conditions)

Before marking any coding task complete, all applicable checks must pass from the repository root:

1. `./gradlew lintDebug --console=plain` — Android Lint static analysis (zero errors; review any new warnings).
2. `./gradlew testDebugUnitTest --console=plain` — Full JUnit unit & live-socket FTP protocol test suite.
3. `./gradlew assembleDebug --console=plain` — Verify full Kotlin/Compose/Room KSP compilation and DEX packaging.
