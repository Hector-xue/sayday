[![日日说 Sayday](docs/brand/cover.webp)](https://sayday.ivyea.com/)

简体中文 · [English](README_EN.md)　 [下载 v0.0.37 预发布版](https://github.com/Hector-xue/sayday/releases/tag/v0.0.37) · [看 18 秒实录](https://sayday.ivyea.com/#preview) · [更新说明](docs/release-notes/v0.0.37.md)

# 日日说 Sayday

**听懂一句英语，再把它说出来。** 日日说为中文母语学习者安排每天的复习、听力和跟读。先听一遍，再对照原句录音，找出需要重练的音。备好资源后可离线练习，AI 陪练按需接入。代码以 [MIT](LICENSE) 开源，应用仍在预发布阶段。

<p align="center">
  <img src="docs/demo/today.webp" width="39%" alt="示例 A2 学习计划，复习、新词、听力与跟读">
  <img src="docs/demo/lines.webp" width="39%" alt="在伦敦新家门口与室友对话，逐句查看中文释义">
</p>

*预发布版网页实拍，使用全新学习记录完成定级。网页内测需权限，下载安装包即可在本机开始。*

## 先练一段对话

1. **安装。** [Android arm64 APK](https://github.com/Hector-xue/sayday/releases/download/v0.0.37/sayday-v0.0.37-arm64.apk) 可能需要允许对应浏览器或文件管理器安装未知来源应用。[全部安装包](https://github.com/Hector-xue/sayday/releases/tag/v0.0.37)含 Windows x64 安装程序、macOS 通用 DMG、Linux x86_64 AppImage 和 amd64 DEB。Chrome / Edge 划词扩展需解压 ZIP，再到扩展程序的开发者模式加载解压目录。
2. **定级。** 选目标和每日时长，完成词汇小测。「今天」会安排新词、听写、听力和跟读，FSRS 按复习表现安排下次见面。忙时可选两分钟的短练习。
3. **先听后看。** 打开《伦敦生活》第一集 *The Wrong Key*。刚到新家的 Lin 打不开门，[听第一句](https://sayday.ivyea.com/audio/us/e/s1e1-0.mp3)，试着听出哪个词说明出了问题，再点开译文，跟着停顿读一遍。
4. **找一个音重练。** 允许麦克风访问后录音，查看[逐音反馈示例](docs/demo/shadow.webp)。这是官网已有示例分数。可以在发音实验室用最小对立、口型图和语调曲线练习，再听前后两次录音。评分和分项 CEFR 估计仅用于练习。

通勤时用「听学」听单词拼读、释义和例句。课程还包括四季 A2 到 C1 的分支剧集、工作英语、雅思各项练习和模考。界面可切换荧光笔、纸与墨、经典及对应深色模式。

## 离线练习、AI 与学习记录

- **出门前先联网。** 准备好示范音频、课程和所需模型。Android 版首次使用音素打分需下载模型，语音识别另需 Moonshine。已备好的复习、词典、跟读打分、剧集和听读练习可在本机进行。新资源、版本检查和外部模型仍需要网络。
- **可选 AI。** 在「设置 → 你自己的 AI → 接入」选择 DeepSeek、通义千问、Kimi、智谱 GLM、硅基流动、OpenAI、Claude、OpenRouter、本机 Ollama 或兼容 OpenAI 的端点。按服务要求填写密钥，服务商可能收费。Emma 对话、日记和写作批改、错题解释及口语模考评分会向所选服务发送相关文字。口语模考使用本地转写的文本，普通跟读录音在设备上评分。
- **迁移和备份。** 可在同一 Wi-Fi 下扫码面对面同步，或导出再导入备份。Android 版每天尝试写入「下载/Sayday」，换机前在「设置 → 数据」核对上次备份并另存副本。网页存储可能受浏览器限制，清理数据前先导出。在「设置 → 关于 → 检查更新」查看新版本。

## 从源码运行

使用 Node.js 22、npm、Bash、curl 和 sha256sum。在仓库根目录执行。脚本从 GitHub 下载约 122 MB 的音素模型并校验摘要，从 Hugging Face 获取音素表。请先阅读下方的模型授权说明。

```bash
bash scripts/fetch-phone-model.sh
cd apps/web
npm ci
bash ../../scripts/prepare-web-assets.sh
npm test
npm run dev
```

打开终端给出的本机地址。在 `apps/web` 中用 `npm run build` 构建 PWA，静态托管 `dist/` 时使用 HTTPS 以支持麦克风和 Service Worker。浏览器持久化依赖可用存储。桌面和 Android 构建分别见 [desktop](.github/workflows/desktop.yml) 与 [android](.github/workflows/android.yml)，版本标签触发发行。

- [React + TypeScript 前端](apps/web)与 [Tauri 2 外壳](apps/native)共用练习流程。音素评分在 [speech](packages/speech)，离线转写在 [asr](packages/asr)。[课程与音频构建](content)包含原创剧集和模拟练习。
- [接入自己的助手](packages/agent/README.md)支持 MCP、Skill 和 HTTP。另见[机器人与自建同步](docs/机器人.md)、[自动化测试](.github/workflows/ci.yml)与 [Issue 反馈](https://github.com/Hector-xue/sayday/issues)。远程工具及机器人需另行部署，输入交由对应服务处理。
- [早期技术验证](docs/M0-技术验证报告.md)记录了 CTC-GOP 与树模型校准、JS 与 Python 对照、SILK 编码及浏览器存储测试。在该次 speechocean762 评测中，音素级分数与人工评分相关约 0.60。当前模型和校准表需配套使用，见[口音微调方案](docs/口音微调方案.md)。

## 第三方资源与授权

代码采用 [MIT](LICENSE)。课程、模型、语料、音频、字体和品牌资产需分别核对权利。**Charsiu 模型权重的授权仍需在正式发行或再分发前确认。**

- [Charsiu](https://huggingface.co/charsiu/en_w2v2_ctc_libris_and_cv) 的上游代码为 MIT，本项目尚未确认权重许可。引用 Zhu 等，*Phone-to-audio alignment without text*, ICASSP 2022。[speechocean762](https://www.openslr.org/101/) 用于评测与校准，Junbo Zhang 等，CC BY 4.0。仓库 `spikes/m0/web/samples/u*.f32` 含三条录音的派生数据。
- [CMUdict](packages/speech/cmudict.LICENSE) 发音词典采用 BSD。[ECDICT](https://github.com/skywind3000/ECDICT) 词表与释义采用 MIT。[Brown 语料库](https://www.nltk.org/nltk_data/) 仅统计词性比例，不随应用分发。
- [Tatoeba](https://tatoeba.org/) 例句与人工译文采用 [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)，保留原句号，早期部分由 [ManyThings](https://www.manythings.org/anki/) 整理。跟读示例及实录中 *rarely* 的[原句](https://tatoeba.org/en/sentences/show/1159854)来自 tinytina，[译句](https://tatoeba.org/en/sentences/show/1088539)来自 hkfreddy。*numerous* 的[原句](https://tatoeba.org/en/sentences/show/1697745)来自 shanghainese，[译句](https://tatoeba.org/en/sentences/show/1695387)来自 Venki。繁体译文转为简体显示。
- [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M)（[ONNX](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX)）用于预合成英文示范音频，Apache-2.0。[kokoro-js](https://github.com/hexgrad/kokoro/tree/main/kokoro.js) 为 Apache-2.0，仅用于构建音频包，其内含的 GPL-3.0 eSpeak NG 自 v0.0.4 起不随浏览器合成组件分发。[Moonshine base](https://huggingface.co/UsefulSensors/moonshine-base)（[ONNX](https://huggingface.co/onnx-community/moonshine-base-ONNX)）用于语音识别，MIT。
- [Bricolage Grotesque](https://github.com/ateliertriay/bricolage)、[Newsreader](https://github.com/productiontype/Newsreader) 和 [Noto Serif SC](https://github.com/notofonts/noto-cjk) 子集采用 [SIL OFL 1.1](apps/web/public/licenses)。[ts-fsrs](https://github.com/open-spaced-repetition/ts-fsrs)、onnxruntime-web、onnxruntime-node、silk-wasm 和 MCP SDK 采用 MIT，SQLite WASM 为公有领域。[品牌图标](assets/brand)归本项目所有。

[Ivyea 全系列](https://ivyea.com/)　[划词与写作翻译](https://translate.ivyea.com/) · [用 Note 记例句](https://note.ivyea.com/) · [IvyeaAgent](https://agent.ivyea.com/)
