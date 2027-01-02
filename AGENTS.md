# Project Rules & Guidelines

## Communication & Language
- Always communicate with the user in Hebrew, concisely and directly.
- All app UI text, labels, notifications, and messages must be in Hebrew (RTL).
- Ask for confirmation before pushing major architectural changes or breaking changes.

## Tech Stack & Build
- Android application built and packaged into an APK via GitHub Actions.
- Never break the GitHub Actions build workflow. Always verify syntax, imports, and types before pushing.
- If a change requires a new APK build (e.g., native permissions, notifications, background services), explicitly note "(דורש APK חדש)" in your summary.

## Coding & UI Standards
- Minimal diff: Only touch files directly related to the requested task. Never refactor, rename, or alter unrelated screens or working features.
- Keep layouts clean, responsive, and properly aligned for Hebrew RTL.
- Do not remove existing user preferences, sticky headers, or navigation behavior unless explicitly requested.

## Workflow
- Work on one small batch of tasks at a time.
- When finished, summarize in Hebrew as a short numbered list: what was changed, which files were modified, and whether a new APK is needed.
- If something is unclear or has two valid approaches, list it under "פתוח, מחכה להחלטה שלך:" before implementing.
