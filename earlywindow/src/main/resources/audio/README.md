# BGM audio

Place the two BGM tracks here:

- `loading.ogg` — plays on the early loading window
- `title.ogg` — fades in on the title screen

Format: **OGG Vorbis**, mono or stereo, 44100 Hz recommended. Keep each file in the
2–5 MB range since they are bundled into the earlywindow JAR.

Loaded by `AudioManager` via `EarlyResourceLoader.loadByteArray("audio/<name>.ogg")`.
Audio is best-effort: if a file is missing or fails to decode, a warning is logged and
playback is silently disabled — the loading and title screens still render normally.
