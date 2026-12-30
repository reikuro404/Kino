<p align="center">
  <img src="brand/lockups/b-lockup-mono-22d3ee.svg" alt="Kino Logo" width="280" />
</p>

# Kino — Universal Ad-Free Android Video Player

> **Made By [Reikuro404](https://github.com/reikuro404)**

A fast, zero-ads native Kotlin + Jetpack Compose video player powered by **AndroidX Media3** and **Jellyfin FFmpeg** decoders, with **Next Player-style gestures** and **Tor SOCKS5 (`.onion`) streaming**.

## Download & Install
- **Android (APK):** Download the latest `.apk` from [GitHub Releases](https://github.com/reikuro404/Kino/releases/latest).

## Features
- **Universal Codecs & Containers:** MKV, MP4, MOV, AVI, FLV, WebM, TS, Ogg, HLS (`.m3u8`), DASH (`.mpd`), RTSP — with FFmpeg software fallback for AC3, EAC3, DTS, TrueHD, FLAC, ALAC, Opus, HEVC, VP9, and AV1.
- **Next Player Gestures:** Left-side brightness swipe, right-side volume swipe, horizontal seek swipe, double-tap left/right seek, long-press `2.0x` speed boost, screen lock, aspect ratio/zoom toggle, and Picture-in-Picture (PiP).
- **Audio & Subtitles:** 200% Volume Boost (`LoudnessEnhancer`), 5-band Equalizer presets, Audio-Only background mode, multi-track Audio/Subtitle switching, local `.srt`/`.ass`/`.ssa`/`.vtt` loading, and online OpenSubtitles search.
- **Network & Tor `.onion` Streaming:** Stream HTTP/HTTPS/HLS/DASH/RTSP or `.onion` links automatically routed through a local Tor SOCKS5 proxy (e.g. Orbot on `127.0.0.1:9050`), with optional custom `User-Agent` and `Referer` headers.
- **Folder Browser & Watch Resume:** Fast `MediaStore` folder grouping, search, sort, and automatic playback position resume.
