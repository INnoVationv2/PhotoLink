## Acceptance Criteria

Every change must satisfy the following before completion:

1. **One change, one goal**: Keep commits and PRs scoped to a single coherent objective. Do not bundle unrelated UI tweaks, dependency bumps, and refactors.
2. **Fix the class, not the sample**: When fixing a defect on one screen or transport (e.g., inset clipping, missing file check, ripple suppression), inspect sibling screens/transports and fix every occurrence together.
3. **Design compliance**: Every UI change must uphold `DESIGN.md` — Dark Slate tokens, `1dp` hairline borders, no Material ripples/shadows, reserved CTA accent color, uniform row/button heights, and portrait + landscape safe-area insets.
4. **Honest verification record**: Explicitly state which automated checks ran (`lintDebug`, `testDebugUnitTest`, `assembleDebug`) and plainly note what requires physical hardware verification on the Sony A7C II + Android phone.
