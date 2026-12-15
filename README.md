# Atypical speech keyboard (Android)

An Android app for a person whose speech strangers find hard to understand, built for a young Hebrew speaker with Down
syndrome. Speech recognition runs **on the phone**, with a model fine-tuned to that one person's voice (see
[atypical-speech-asr](../atypical-speech-asr)). No audio leaves the phone for recognition.

What it does:
- **Talk screen** (the launcher icon): hold the big 🎤 and speak. The words appear huge for the other person and are read
  aloud. 🔄 flips the text for someone sitting across. The listener taps 👍 "הבנתי" and the speaker gets a ⭐, with
  confetti, a daily goal, a streak and a new sticker every 5 stars. ✗ just says "let's try again". There are no
  penalties and almost no text, for someone who can't read much.
- **Voice keyboard** for any app: hold to talk (or tap, tap), big ✓ / ✗ and 🔊 read-back. In search boxes (YouTube,
  YT Music, Google, Maps…) it searches right away.
- **Keyboard per app** (optional): the voice keyboard in search and listening apps, the regular keyboard everywhere
  else, switched automatically.
- **WhatsApp transcripts** (optional): when the speaker sends a voice note, the app transcribes it on the phone and posts
  `📝 <text>` in that chat, so friends who don't know them can read it. It uses an accessibility service, and only posts
  while that chat is open.
- **Recordings for training:** every keyboard and talk-screen recording is kept with the model's text (and whether the
  listener understood it), to be labeled and used for the next round of training.

The UI is Hebrew and written for one user. Expect to adapt texts and choices for someone else.

## Build

1. Android Studio (or its JDK 17) and the Android SDK.
2. Download `sherpa-onnx-2.0.3.aar` from the [sherpa-onnx releases](https://github.com/k2-fsa/sherpa-onnx/releases)
   into `app/libs/`.
3. `cp .env.example .env` and fill it in: launcher name, app id, settings PIN, an optional Gemini key for a natural
   read-aloud voice.
4. `./gradlew assembleDebug`, then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

## The model

The app needs a NeMo TDT transducer exported for sherpa-onnx (`encoder.int8.onnx`, `decoder.int8.onnx`,
`joiner.int8.onnx`, `tokens.txt`); see `tools/export_sherpa_onnx.py` in
[atypical-speech-asr](../atypical-speech-asr).
- **Where it goes:** copy the four files into `Android/data/<APP_ID>/files/model/` on the phone (USB file transfer works).
- **Speed:** on a 2018 phone (Galaxy S9+, 4 threads) a 5 s utterance takes about 1 s. The int8 model gave the same
  accuracy as the GPU model.
- **Memory:** the app frees the model (~1 GB) after 15 minutes without use.

**A personal model is personal data.** It is trained on one person's voice: don't publish it.

## Setup on the phone

1. Install; open the app; allow microphone and storage.
2. Hold the top bar for 3 seconds → PIN → settings: enable the keyboard, then (for WhatsApp) the accessibility service.
3. Optional, over adb once: `adb shell pm grant <APP_ID> android.permission.WRITE_SECURE_SETTINGS`. This lets the app
   switch keyboards per app, and turn its accessibility service back on after a force-stop or update (some Samsung
   phones turn it off).
4. Exempt the app from battery optimization (Samsung kills background services otherwise).

## Code map

| | |
|---|---|
| `ui/TalkActivity` | the talk screen (main) |
| `core/Game` | stars, streak, stickers |
| `ui/MainActivity` | hidden settings |
| `ime/VoiceKeyboard` | the keyboard |
| `core/KeyboardSwitcher` | keyboard per app |
| `core/OnDeviceEngine`, `core/Engines` | sherpa-onnx, model loading |
| `core/Recorder` | microphone + simple voice activity detection |
| `core/Speaker` | Gemini streaming TTS with cache, falling back to Android TTS |
| `whatsapp/VoiceNoteWatcher` | notices the speaker's new voice notes (the microphone was used for as long as the note) |
| `whatsapp/WaAccessibility` | posts the text in the chat |
| `whatsapp/Bridge*` | client for an optional companion process that posts the text as a reply in the background. The companion is **not** included: it would be an unofficial WhatsApp client, which WhatsApp's terms don't allow. Without it the app falls back to the accessibility service. |

Targets Android API 29 on purpose: it keeps plain file access to WhatsApp's media folder on Android 10. It is
sideloaded, not for the Play Store.

## License

MIT (see LICENSE).
