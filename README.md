# Hi-Res Studio

**Studio-grade Hi-Res Voice Recorder, Real-Time Vocal FX Rack, Dual-Source Headphone Monitor, and Virtual Microphone Streamer for Android 14+.**

Built with **Jetpack Compose + Liquid MIUix**, a **C++20 NDK DSP Engine**, **DeepFilterNet 3** neural denoising, and **LSPosed / ShadowHook** per-app audio routing.

---

## Features

### 1. Voice Recorder
- **Lossless WAV Capture:** Up to **192 kHz / 32-bit Float** or **16-bit PCM** (Mono & Stereo) saved directly to `Music/HiResMic`.
- **Input & Monitoring:** Real-time **Input Gain** (`-12 dB` to `+30 dB`), **Peak Limiter (`-1 dBFS`)**, and **Signal Level (dBFS)** metering.
- **Dual-Source Headphone Monitor:** Independently toggle **Voice Return** (processed mic + FX) and **Music Return** (backing tracks), plus **Audience Delay Preview** (`Auto`, `Call 80 ms`, `Voice Chat 140 ms`, `Live Stream 250 ms`, or custom `0–500 ms`) so you can hear exact listener timing without adding delay to your recording or live stream.

### 2. EQ Studio
- **Noise Reduction:**
  - **Vocal Safe:** Zero-latency adaptive expander that gently softens room hiss between phrases while keeping sustained notes, falsetto, and vibrato natural.
  - **Neural Denoise (DeepFilterNet 3):** High-precision AI voice isolation with phase-aligned **Dry/Wet Blend** (`0–100%`), **Attenuation Limit**, and **Residual Polish**.
  - **Noise Gate:** Zero-latency downward gate for spoken voice and noisy rooms, plus an **80 Hz Low-Cut Filter**.
- **Studio FX Rack:**
  - **Signature Vocal Chains:** 1-tap presets (*Clean Vocal*, *Pop Lead*, *Velvet R&B*, *Stage Live*, *Broadcast*, *Bypass All*).
  - **8-Slot Signal Chain:** *Parametric EQ (7-Band)*, *De-Esser*, *Compressor*, *Analog Warmth*, *Vocal Doubler*, *Stereo Delay (Stereo / Ping-Pong / Slapback)*, *Studio Reverb (w/ Pre-Delay)*, and *Master Limiter & Stereo Width*.
- **Frequency Filter & Format:** 4th-order Butterworth bandpass filter (`20–20,000 Hz`) and full sample rate / channel / bit-depth / input source selection.

### 3. Virtual Stream
- **Per-App Audio Routing:** Stream your live processed voice, local music, or both directly into target apps (Discord, games, voice chat, etc.) via an authenticated low-latency PCM pipeline.
- **Latency Sync:** Align vocal timing against backing audio (`-150 ms` to `+150 ms`) with quick presets (`Default 0 ms`, `USB +25 ms`, `Wired +40 ms`, `Bluetooth +120 ms`).
- **Live Media Capture:** Stream YouTube, karaoke, or system media playback alongside your mic (media stays completely unprocessed while your mic stays clean) with **Auto-Duck on Voice**.
- **Persistent Music Library:** Import MP3, WAV, FLAC, M4A, or OGG tracks with automatic local caching, seekbar, loop/shuffle, playback speed (`0.75×–1.5×`), and **Mix Balance**.

### 4. System & Floating Overlay
- **Floating Control Pill:** Draggable overlay with **Overlay Opacity** (`45%–100%`), **Compact Pill Mode**, **Reset Position**, input gain slider, quick mute/stream toggles, and an integrated **Mini Music Deck**.
- **App Scope Manager:** Filter by Microphone Apps / System Apps, enable target apps, and restart them cleanly.
- **Appearance:** Pure Dark Glass, Light Glass, or System theme.

---

## Requirements

- **Android 14+** (API 34+, `arm64-v8a`)
- **Wired / USB-C Headphones** recommended when using **Headphone Monitor**
- *(Optional, for Virtual Stream per-app routing)* **Root + LSPosed** (supports Java `AudioRecord`, Native `AAudio`, and Native `OpenSL ES`)

---

## Usage

1. **Install the APK** from [Releases](../../releases/latest).
2. **Voice Recording:** Open the **Recorder** tab, grant Microphone permission, and tap **Start Recording**.
3. **Singing & Vocal FX:** Open **Studio FX** → **Noise** (choose **Vocal** for zero-latency singing) and **Studio FX** (pick a Signature Vocal Chain or customize individual plugins).
4. **Virtual Stream (LSPosed):**
   - Enable **Hi-Res Studio** in **LSPosed Manager** and select your target apps (e.g., Discord, games).
   - In **System → Apps**, enable the same target apps and tap **Restart**.
   - Open **Stream**, choose **Mic**, **Music**, or **Mic + Music**, and tap **Start Stream**.

---

## Build from Source

```bash
git clone https://github.com/rifatislam01/Hi-Res-Studio.git
cd Hi-Res-Studio
./gradlew :app:assembleRelease
```

> Note: Configure `sdk.dir` in `local.properties` and your own signing config in `app/build.gradle.kts` for release builds.

---

## License

Released under the [MIT License](LICENSE).
