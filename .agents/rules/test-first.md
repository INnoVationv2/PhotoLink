## Test-First Development

- Always write or extend a failing unit test **before** implementing a bug fix or protocol/filter change.
- Test matchers, filters, and parsers against **both** the inputs they must accept and the edge cases they must reject (e.g., `.JPG`/`.jpeg` vs `.ARW`, `.MP4`, `._DSC0001.JPG`).
- Run `./gradlew testDebugUnitTest --console=plain` after changes to confirm zero regressions.
