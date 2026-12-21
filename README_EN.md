<div align="center">

# StarggleAI

An open-source **robot dialogue training** project: built on an agent architecture with a multi-channel asynchronous LLM "director chain", it provides long-range session planning, plot guidance, and state reconciliation for dialogue bots with named characters — in both single-character sessions and multi-character session rooms.

English · [简体中文](README.md)

![License](https://img.shields.io/badge/License-AGPL--3.0-blue)
![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Language-Kotlin-7F52FF?logo=kotlin&logoColor=white)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white)
![minSdk](https://img.shields.io/badge/minSdk-24-green)

</div>

## Screenshots

| Character Plaza | Sessions | Immersive Chat | Session Panel | Profile |
|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/img/StarggleAndroid01.png" width="160"/> | <img src="docs/img/StarggleAndroid02.png" width="160"/> | <img src="docs/img/StarggleAndroid03.png" width="160"/> | <img src="docs/img/StarggleAndroid04.png" width="160"/> | <img src="docs/img/StarggleAndroid05.png" width="160"/> |

> Left to right: **Character Plaza** (category search & recommendations) → **Sessions** (conversation list) → **Immersive chat** (narration/action text, streaming replies, TTS playback) → **Session panel** (deep-thinking toggle, character editing, chat history import/export, reply-length hints) → **Profile** (local mode & privacy notes, AI model management, data backup, language switch).

## Technical Overview

- **Architecture**: MVVM (Jetpack Compose + Room + Retrofit), single-Activity navigation
- **Database**: Room (31 tables / 29 DAOs)
- **Networking**: Retrofit + OkHttp (SSE streaming / REST)
- **On-device**: vector-embedding memory, character card import/export, TTS synthesis

## Features

### Conversation Forms

- **Single-character sessions**: streaming replies, opening-line editing, suggested replies, backgrounds, TTS, JSON structured output, history import/export
- **Multi-character session rooms**: speaker routing across characters, narrator "Mark" system (auto/manual), scene switching, tap a character to trigger a line
- **Adventure mode**: ReAct loop with tool calls (search_world / search_role), `[STATE]` markers, background async chains (summary / character snapshot / memory index / world-state reconciliation / director arc & plot guidance)

### Access & Content

- **Multi-provider model access**: any OpenAI-compatible endpoint, local Ollama supported; purpose-routed async lanes (async1..15)
- **Character cards**: create / edit / clone / import / export, scene-level persona and reply-length control
- **i18n**: Chinese / English, follows system locale

## Run Modes

| Mode | Description | Default |
|---|---|---|
| Standalone | Model endpoints configured by the user (cloud OpenAI-compatible API or local Ollama) | ✅ Default |
| Online | Connects to the Starggle cloud gateway; models routed per purpose | Off by default, can be enabled in settings |

In standalone mode, prompt placeholders are expanded on-device; in online mode, raw placeholders are uploaded and expanded server-side (see `StarggleGateway`).

## Build Requirements

- Android Studio (AGP 8.13+)
- JDK 17
- compileSdk 36 / minSdk 24 / targetSdk 36

```bash
./gradlew assembleDebug        # or open and run in Android Studio
./gradlew testDebugUnitTest    # unit tests
```

The first build compiles the NDK module under `app/src/main/cpp/`; install the NDK when Android Studio prompts.

## Project Structure

```
app/src/main/java/com/ai/stargglechat/
├── config/      # app-wide config (logging, server addresses, switches)
├── data/        # dao / entity / appDatabase / migration / repository / service / util
├── embedding/   # vector model config
├── native/      # Kotlin wrappers over the NDK module
├── network/     # networking (Retrofit client, LLM adapters, gateway)
├── ui/          # *Screen.kt and *ViewModel.kt
├── MainActivity.kt
└── StarggleChatApp.kt   # Application: database init, dependency assembly
```

## Documentation

- [Feature inventory](starggle.md) — full feature list (Chinese)
- [Async LLM core business notes](docs/APP异步LLM核心业务说明.md) — 15 async lanes & routing design (Chinese)
- [On-device embedding model card](docs/EMBEDDING_MODEL.md) — EmbeddingGemma model card

## A Note on the Native Layer

`app/src/main/cpp/` contains legacy security-hardening facilities (anti-debug, runtime environment detection, integrity checks, prompt encryption). Notes for this open-source release:

- **Anti-debug monitoring starts only in release (non-debuggable) builds**; the process kills itself if a debugger attaches. Debug builds are entirely unaffected — Java/Kotlin breakpoints work normally, but native-level debugging cannot attach because the ptrace slot is self-occupied.
- **Environment detection** (emulator / root / Xposed) only returns a bitmask and logs — no blocking, no degradation.
- **Integrity checks** use sentinel (all-zero) expected values and are skipped by default, so self-built APKs will not false-positive.
- **Prompt encryption** (`prompt_blobs.h` + native decryption) is anti-tamper obfuscation: both the key and the decryption logic ship with the source. It is **not a confidentiality measure** and is kept only so that self-builds behave identically to maintainer builds.
- If you fork this project, you may remove the entire native security module (delete the matching sources in `CMakeLists.txt` and the startup calls in `StarggleChatApp`; Kotlin references are confined to the `com.ai.stargglechat.native` package).

## Contributing

Issues and PRs are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

Released under the [GNU Affero General Public License v3.0](LICENSE) (AGPL-3.0).

**Trademark notice**: Section 7 of AGPL-3.0 does not grant any trademark rights — the "Starggle" name and associated service marks belong to the project maintainer. Derivative works must be distributed under a distinguishable name.
