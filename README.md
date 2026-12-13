# Website: https://nothing-macro-stack.amusingdecor16.chatgpt.site/
# Nothing Macro Stack

An Android app exploring macro focus stacking on Nothing phones.

## First milestone: camera capability diagnostics

The first release inspects camera devices exposed through Android Camera2 and reports:
- Camera ID and lens facing
- Sensor pixel-array dimensions
- Minimum focus distance, when reported
- Manual sensor and RAW capability flags
- JPEG and RAW output sizes, when available

This is a feasibility check, not a promise that every phone exposes manual focus or full-resolution output to third-party apps. Results depend on the phone's camera HAL and firmware.

## Technology

- Kotlin
- Android Camera2 API
- Jetpack Compose
- Minimum Android API 26
- Compile SDK 35

## Roadmap

1. Camera capability diagnostics
2. Live camera preview and manual-focus feasibility test
3. Focus-bracket capture
4. Frame alignment and focus-map generation
5. Focus fusion and export
6. Device testing, performance tuning, and release preparation

## Device note

The initial target is the user's Nothing phone. Confirm the exact model and test its physical cameras before making device-specific claims. A 50 MP sensor specification alone does not guarantee that a third-party app can access 50 MP capture, manual focus, or the same close-focus range as the stock camera.
