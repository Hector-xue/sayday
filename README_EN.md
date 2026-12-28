[![Sayday](docs/brand/cover.webp)](https://sayday.ivyea.com/?lang=en)

[简体中文](README.md) · English　 [Download v0.0.37 pre-release](https://github.com/Hector-xue/sayday/releases/tag/v0.0.37) · [18-second walkthrough](https://sayday.ivyea.com/?lang=en#preview) · [Release notes](docs/release-notes/v0.0.37.md)

# Sayday 日日说

**Hear a line of English, then say it yourself.** Sayday combines spaced review, listening and shadowing for Chinese-speaking learners of English. Listen before reading the transcript, record your attempt and pick a sound to practice again. Prepare resources for offline study or connect an optional AI tutor. The code is [MIT-licensed](LICENSE). The app is still in pre-release.

<p align="center">
  <img src="docs/demo/today.webp" width="302" alt="A2 daily plan with review, vocabulary, listening and shadowing">
  <img src="docs/demo/lines.webp" width="302" alt="A London flatmate conversation with line-by-line Chinese translations">
</p>

*Captured from the pre-release web app after placement in a fresh profile. The hosted web test requires access. Download a build to start locally.*

## Try a conversation

1. **Install.** The [Android arm64 APK](https://github.com/Hector-xue/sayday/releases/download/v0.0.37/sayday-v0.0.37-arm64.apk) may require permission to install apps from your browser or file manager. [All downloads](https://github.com/Hector-xue/sayday/releases/tag/v0.0.37) include Windows x64 setup, macOS universal DMG, Linux x86_64 AppImage and amd64 DEB. For the Chrome or Edge word lookup extension, unzip the archive, enable Developer mode on the extensions page and select Load unpacked.
2. **Find a starting point.** Pick a goal, set your daily time and take the vocabulary placement quiz. 今天 (Today) schedules new words, dictation, listening and shadowing. FSRS uses your recall history to schedule reviews. Busy days have a two-minute option.
3. **Listen before reading.** In *The Wrong Key*, the first episode of *Life in London*, Lin is locked out of a new flat. [Listen to the first line](https://sayday.ivyea.com/audio/us/e/s1e1-0.mp3). What tells you something is wrong? Reveal the translation, then repeat the line with the same pauses.
4. **Practice one sound.** Allow microphone access to record an attempt. See a [sample phoneme report](docs/demo/shadow.webp) from the official site. Try minimal pairs, mouth diagrams and pitch contours in the pronunciation lab. Compare recordings before and after practice. Scores and CEFR estimates are learning aids.

For hands-free listening, 听学 plays spelling, definitions and examples. Explore four seasons of branching stories from A2 to C1, workplace English, IELTS exercises and mock tests. The marker, paper-and-ink and classic themes each have a dark variant.

## Offline use, AI and your records

- **Prepare online first.** Download the sample audio, lessons and models you need. Android downloads the scoring model on first use. Speech recognition requires Moonshine separately. With resources available locally, you can review, look up words, score shadowing attempts, follow episodes and practice listening and reading offline. New resources, update checks and remote providers require a connection.
- **Optional AI.** In 设置 → 你自己的 AI → 接入 (Settings → Your AI → Connect), choose DeepSeek, Qwen, Kimi, GLM, SiliconFlow, OpenAI, Claude, OpenRouter, local Ollama or an OpenAI-compatible endpoint. Supply a key if required. Providers may charge fees. Emma chat, journal and writing feedback, explanations and mock speaking assessments send relevant text to your chosen endpoint. The speaking assessment uses a local transcript. Ordinary shadowing recordings are scored on-device.
- **Move or back up.** Scan a code on the same Wi-Fi network for device-to-device sync or export and import a backup. Android attempts a daily backup in Downloads/Sayday. Check the latest backup under 设置 → 数据 (Settings → Data) and save another copy before moving devices. Browser storage varies. Export before clearing it. Check for updates under 设置 → 关于 → 检查更新.

## Run from source

Use Node.js 22, npm, Bash, curl and sha256sum. Run from the repository root. The setup script downloads a roughly 122 MB scoring model from GitHub, verifies its checksum and fetches the phoneme vocabulary from Hugging Face. Review the model terms below first.

```bash
bash scripts/fetch-phone-model.sh
cd apps/web
npm ci
bash ../../scripts/prepare-web-assets.sh
npm test
npm run dev
```

Open the local URL printed by Vite. Run `npm run build` in `apps/web` for a PWA. Serve `dist/` over HTTPS for microphone and service worker support. Persistence depends on available browser storage. Version tags trigger [desktop](.github/workflows/desktop.yml) and [Android](.github/workflows/android.yml) releases.

- The [React and TypeScript client](apps/web) and [Tauri 2 shell](apps/native) share the learning flow. See [speech](packages/speech) for phoneme scoring, [asr](packages/asr) for offline transcription and [content](content) for original stories, mock exercises and audio generation.
- [Integrate an assistant](packages/agent/README.md) using MCP, Skills or HTTP. See [bots and self-hosted sync](docs/机器人.md), [automated tests](.github/workflows/ci.yml) and [issues](https://github.com/Hector-xue/sayday/issues). Remote tools and bots need separate deployment and process the inputs you share.
- The [early validation report](docs/M0-技术验证报告.md) covers CTC-GOP and tree calibration, JS and Python comparisons, SILK encoding and browser storage. In that speechocean762 evaluation, phoneme scores correlated with human ratings at about 0.60. Keep the model and calibration table together. See [accent adaptation](docs/口音微调方案.md).

## Credits and third-party terms

The [MIT license](LICENSE) covers the code. Check the terms of course materials, models, corpora, audio, fonts and brand assets separately. **Confirm the Charsiu weights’ licensing before a stable release or redistribution.**

- [Charsiu](https://huggingface.co/charsiu/en_w2v2_ctc_libris_and_cv) upstream code is MIT. The project has yet to confirm the license for the weights. See Zhu et al., *Phone-to-audio alignment without text*, ICASSP 2022. [speechocean762](https://www.openslr.org/101/) by Junbo Zhang et al. is used for evaluation and calibration under CC BY 4.0. Files in `spikes/m0/web/samples/u*.f32` include derivatives of three recordings.
- [CMUdict](packages/speech/cmudict.LICENSE) pronunciation dictionary is BSD. [ECDICT](https://github.com/skywind3000/ECDICT) vocabulary and definitions are MIT. [Brown corpus](https://www.nltk.org/nltk_data/) part-of-speech counts inform ordering. The corpus is not distributed.
- [Tatoeba](https://tatoeba.org/) examples and human translations are under [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/), with source IDs retained. Some early sets came through [ManyThings](https://www.manythings.org/anki/). The sample report and walkthrough feature *rarely* by [tinytina](https://tatoeba.org/en/sentences/show/1159854), translated by [hkfreddy](https://tatoeba.org/en/sentences/show/1088539), and *numerous* by [shanghainese](https://tatoeba.org/en/sentences/show/1697745), translated by [Venki](https://tatoeba.org/en/sentences/show/1695387). Traditional Chinese is displayed in simplified characters.
- [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) ([ONNX](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX)) generates English demonstration audio in advance, Apache-2.0. [kokoro-js](https://github.com/hexgrad/kokoro/tree/main/kokoro.js) is Apache-2.0 and used only to build audio packs. Browser synthesis with its bundled GPL-3.0 eSpeak NG was removed in v0.0.4. [Moonshine base](https://huggingface.co/UsefulSensors/moonshine-base) ([ONNX](https://huggingface.co/onnx-community/moonshine-base-ONNX)) supplies speech recognition under MIT.
- [Bricolage Grotesque](https://github.com/ateliertriay/bricolage), [Newsreader](https://github.com/productiontype/Newsreader) and [Noto Serif SC](https://github.com/notofonts/noto-cjk) subsets use [SIL OFL 1.1](apps/web/public/licenses). [ts-fsrs](https://github.com/open-spaced-repetition/ts-fsrs), onnxruntime-web, onnxruntime-node, silk-wasm and MCP SDK are MIT. SQLite WASM is public domain. [Brand icons](assets/brand) belong to this project.

[Ivyea](https://ivyea.com/?lang=en)　[Selection and writing with Translate](https://translate.ivyea.com/?lang=en) · [Collect sentences in Note](https://note.ivyea.com/?lang=en) · [IvyeaAgent](https://agent.ivyea.com/?lang=en)
