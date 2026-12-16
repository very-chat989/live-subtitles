# Architecture and decisions

## Flow
    MainActivity (Home / Settings, EN+AR)  --permissions-->  CaptureService (foreground)
    CaptureService: AudioRecord (playback capture of THIS phone's apps only)
        |-- Cloud   : Deepgram WebSocket (interim words) -> Google Translate per interim -> overlay
        '-- Offline : energy gate + Silero VAD -> Whisper small (partial every ~1 s, final at pause)
                      -> ML Kit per-language packs -> overlay
    SubtitleOverlay: fixed-width caption panel, drag, lock (click-through), fade
    Support: Prefs (all settings) · History · Report (log) · CrashLog · Diagnostics (self-test) · Ui (EN/AR)

## Decisions and the numbers behind them
Android version share, Google/Android Studio data of 1 Oct 2026 (via Android Authority / capgo):
Android 16 25.4%, 14 15.3%, 15 14.7%, 13 11.8%, 11 10.5%, 12 9.6%, 10 5.7%, 9 3.1%. StatCounter (Jul 2026) ranks
16, 15, 13, 14, 12, 11 in that order, so the sources differ; both agree the spread is wide.

- minSdk 29 (Android 10): playback capture does not exist below it. Android 10+ is roughly 94% of devices
  (88.2% for 11+, plus 5.7% for 10).
- 43.6% of devices run Android 13 or older and 56.4% run 14 or newer, so BOTH paths are handled:
  notification permission only on 13+, foreground-service types on 14+, single-use screen-capture token on 14+
  (the capture dialog appears every Start).
- Android 11 alone is still 10.5%: do not use APIs newer than 29 without a version check.
- targetSdk 35 and `enableOnBackInvokedCallback=false`: moving to 36 turns predictive back on by default and would
  need a back-callback rewrite first.
- arm64-v8a only: smaller APK; virtually all phones from the last years. The self-test reports the CPU.
- Arabic UI + RTL: the user base is Arabic-speaking; strings sit next to the English at each call site, no resource
  juggling, easy to add a third language.

## Failure handling
- Cloud drops or keys fail -> offline engine loads and continues (no manual action).
- Offline pack missing -> original text shown, never a crash.
- Any uncaught crash -> written to crash.txt, offered for sharing on next launch.
- Self-test (Settings > Permissions) checks OS, CPU, permissions, storage, native library, models, packs, internet and
  both API keys (with latency) and can be shared.

## Not guaranteed
Nothing here has been compiled or run on a device. See TESTING.md for what must be verified.
