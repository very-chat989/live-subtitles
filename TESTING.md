# Test checklist (do these on a real phone, report any failure with the self-test text)

0. Settings > Run self-test: every line should be a check mark except optional ones.
1. Build: `gradle assembleDebug` succeeds. If not, send the first error lines.
2. First run: overlay permission -> audio permission -> capture dialog -> overlay shows "Translating phone audio".
3. Play a YouTube video in each language (EN, DE, FR, AR). Subtitles appear and follow the speaker.
4. Talk next to the phone while a video is PAUSED: nothing may appear (phone-audio-only requirement).
5. Talk over a playing video: only the video's speech is translated, not yours.
6. Start a WhatsApp voice/video call: its audio must not be translated.
7. Netflix / DRM app: expect silence, and the "no phone audio" notice after 20 s.
8. Full-screen video, rotation, lock switch (touches pass through), drag, top/middle/bottom.
9. Airplane mode with models + packs downloaded: offline engine works. Toggle airplane mode on during a cloud session:
   it must switch to offline within a few seconds.
10. Wrong Deepgram/Google key: clear error, no crash; self-test shows "rejected".
11. Arabic UI + RTL layout, dark mode, long session (30 min): battery drop, no crash, memory stable.
12. Android versions to cover first (largest shares): 16, 14, 15, 13, 11.
Record: delay from end of sentence to translation on screen (cloud and offline), per phone model.
