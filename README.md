# Live Subtitles — NOT compiled, NOT device-tested

Real-time audio -> subtitles on screen. Two engines:

- CLOUD (fast, used when online and both keys are set): Deepgram streaming recognition sends
  interim words while the person is still speaking; each interim text is translated at once with
  Google Cloud Translation, so the translation is already on screen when the sentence ends.
  Expected delay: well under a second. Cloud recognition does NOT cover Arabic or Turkish.
- OFFLINE (backup, or when you pick Arabic/Turkish as the spoken language): the pipeline below.
  Segment-based, so slower (roughly 2-5 s after a pause).

If the cloud drops mid-session the app loads the offline models and continues (audio is lost for a
few seconds while they load). It does not return to cloud until you press Start again.

Get keys: Deepgram console (API key) and Google Cloud console (enable Cloud Translation API, create a key).
Both are paid per use. Enter them in the app under "Speed engine".

Offline pipeline:

    device audio (MediaProjection playback capture)  or  microphone fallback
      -> Silero VAD (only speech wakes the heavy models: saves battery)
      -> Whisper small int8 (sherpa-onnx): speech recognition + language detection
      -> ML Kit on-device translation packs (about 30 MB per language, downloaded individually)
      -> floating overlay (original shown first, translation replaces it)

## Build
1. Download this file into `libs/` (keep the name):
   https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3/sherpa-onnx-static-link-onnxruntime-2.0.3.aar
   If that URL 404s, pick another release that has a `static-link-onnxruntime` AAR and change the file name in `build.gradle.kts` and `.github/workflows/apk.yml`.
2. Android Studio > Open this folder. Gradle JDK 17. Install SDK 35 if asked. Decline AGP upgrades.
3. Build > Build APK(s). Output: `build/outputs/apk/debug/live-subtitles-debug.apk`
4. No computer: push the folder (with `.github`) to GitHub, Actions > APK > download artifact.
5. Install: enable "Install unknown apps" for your file manager, open the APK. An older PoC build with the same id updates in place; if it refuses, uninstall it first.

## First run
1. Settings > Offline use: download the speech model (one file set, all languages) and the translation languages you need.
   After that the app works with no internet (offline engine).
2. Start Listening. The app explains and asks, in order: display over other apps, audio permission (+ notifications), screen-capture dialog.
3. Open a video. Drag the subtitle window, or use Top/Middle/Bottom. "Lock" makes touches pass through to the video.

## Known limits (be aware before testing)
- Apps may forbid capture (Netflix and other DRM apps; apps with allowAudioPlaybackCapture=false). You then get silence; the app warns after 20 s. Use Microphone mode.
- Delay is segment-based: speech is cut at pauses (or 6 s max), then decoded. Expect roughly 2-6 s on a mid/high phone. Not word-by-word streaming.
- Multiple speakers: no speaker separation; overlapping voices produce mixed text.
- Whisper small makes mistakes on noise, music and fast speech. Dialect Arabic is weaker than MSA.
- Translation is greedy decoding (fast, a bit less accurate than beam search). Pair quality varies.
- Needs ~2 GB free RAM; 64-bit ARM phones only (arm64-v8a).
- Device-audio capture needs Android 10+; the mic fallback works on the same versions.
- Screen-capture dialog appears every time you press Start (Android 14+ tokens are single-use).

## Changes in stage 5
- Home screen: one big Start/Stop button, From/To languages with swap, Device audio / Microphone switch, last translations.
  Everything else lives under Settings (subtitle style presets, speed engine + keys, offline models, dark mode, permissions).
- Captions: translation large on top, original smaller underneath, fixed-width soft panel, fade in/out, medium-weight font, RTL-aware.
- Fixes: errors are now visible for a few seconds before the service stops; offline mode no longer dies if the translation
  tokenizer fails to load (shows original text instead); resumable downloads with timeouts and a free-space check;
  status text no longer overwritten with "Stopped" after an error.

## Still unverified (please report back after the first build / run)
- Whether the sherpa AAR name/version in build.gradle.kts exists, and that the Kotlin API names match that version.
- ML Kit pack download/translate calls (com.google.mlkit:translate:17.0.3) were written from API knowledge, not run.
- Deepgram and Google request formats were written from documentation knowledge, not run against the live services.

## Stage 6: offline language packs
- The 1.2 GB M2M100 translation model and its tokenizer are gone. Offline translation now uses per-language ML Kit packs
  (EN, DE, AR, FR, ES, TR, RU, IT), downloaded or deleted one by one in Settings > Offline use.
- Needs internet only to download; then works on a plane. The speech model (Whisper small) is one multilingual download.
- Before starting offline, the app lists missing packs. If a pack is missing at run time, the original text is shown untranslated.

## Stage 7: phone audio only, faster
- Default and recommended: only sound played BY the phone is captured (Android playback capture). Your voice, friends in the
  room and other external sounds are not captured. Calls (voice-communication audio) are excluded by Android.
  Microphone mode is hidden unless you enable it in Settings > Advanced.
- Cloud: translation requests are sent as soon as the line is free (newest text always goes next), the HTTPS connection is
  opened in advance, endpointing 250 ms. Expected: subtitle follows the speaker within roughly a second.
- Offline: live partial results every ~1 s while someone speaks (original shown first, translation right after), replaced by
  the final result at the end of the sentence. Needs a fast phone; can be turned off in Settings > Advanced.
- If an app forbids capture (e.g. Netflix) there is no sound to translate; the app tells you after 20 s.

## Stage 8
Arabic/English UI with RTL, launcher + notification icons, one-tap self-test (Settings > Permissions), crash report on next
launch, shared Google-translate code, doc files ARCHITECTURE.md (decisions with Android version statistics) and TESTING.md.

## Stage 9 (compile-safety pass)
- Replaced all `catch (_: ...)` (20 places) with a named parameter: `_` is a reserved name there in Kotlin 2.0.x and would
  have stopped the build. Prefs properties reformatted to the plain multi-line getter/setter form.
- Full manual re-read of every file for type, nullability, scope and import errors. No compiler was available, so the first
  real build can still report errors; paste the first lines of the Gradle output when it does.
- Highest remaining risk: the sherpa-onnx Kotlin API in the AAR you download (class and parameter names). If the compiler
  complains about OfflineRecognizer, OfflineWhisperModelConfig, Vad, VadModelConfig or SileroVadModelConfig, the API changed
  between versions; send the error and the fix is a few lines in Offline.kt.

## Stage 10: free fast mode
Only the Deepgram key is required. Without a Google key, each interim sentence is translated on the phone with the
downloaded ML Kit language packs (fast, free). The Google key is optional. gradle.properties now contains
android.useAndroidX=true (needed by the ML Kit dependency).

## Stage 11
Captions show only the LAST two lines of the translation; older words scroll away as new speech arrives
(computed from the real text layout, so it works for Arabic and any font size). The original-text line is now off by
default (Settings > Subtitle style > Show original text) and, when on, shows one line.
