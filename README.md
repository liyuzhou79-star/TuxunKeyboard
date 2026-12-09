# 鯨魚鍵盤 (Whale Keyboard) — v1.0.0

> **鯨魚鍵盤 is a Chinese-first Android keyboard, based on
> [HeliBoardPlus](https://git.svdecoder.org/svdecoder/HeliBoardPlus), which is an unofficial fork of
> [HeliBoard](https://github.com/HeliBorg/HeliBoard), the privacy-conscious open-source Android keyboard.**
> It is not made, reviewed or supported by the HeliBoard developers, so please don't
> report 鯨魚鍵盤 problems to them. The original project:
> [source code](https://github.com/HeliBorg/HeliBoard) ·
> [releases](https://github.com/HeliBorg/HeliBoard/releases/latest) ·
> [F-Droid](https://f-droid.org/packages/helium314.keyboard/) ·
> [IzzyOnDroid](https://apt.izzysoft.de/fdroid/index/apk/helium314.keyboard) ·
> [wiki and FAQ](https://github.com/HeliBorg/HeliBoard/wiki) ·
> [discussions](https://github.com/HeliBorg/HeliBoard/discussions) ·
> [translations](https://translate.codeberg.org/projects/heliboard/) ·
> [dictionaries](https://codeberg.org/Helium314/aosp-dictionaries).

鯨魚鍵盤 lives at <https://github.com/liyuzhou79-star/TuxunKeyboard>, where its issues and releases are.
Everything else, such as layouts, themes, dictionaries and gesture typing, is HeliBoard's and works the same way, so
HeliBoard's wiki applies to it too.

## What it adds

| Feature | What it does |
| --- | --- |
| **Chinese input** | Pinyin → Simplified Chinese (China) and Zhuyin/Bopomofo → Traditional Chinese (Taiwan), with offline conversion dictionaries built into the app. Pinyin is the default language. |
| **Voice key** | A microphone key in the toolbar calls the system's voice input (e.g. Google voice typing) and inserts the recognised text. The keyboard itself does no speech recognition and sends nothing anywhere. |
| **Languages managed by Android** | Keyboard languages are turned on and off in Android's own keyboard settings, like the stock keyboard. They show up in the system's keyboard switcher and work with the navigation bar's switch button. |
| **Own app ID** | `com.tuxun.keyboard`, so it installs next to HeliBoard or the stock keyboard instead of replacing them. |

v1.0.0 leaves out the Emoji Kitchen sticker downloads and the Apple-style emoji downloads that HeliBoardPlus
had; the keyboard itself is fully offline. Nothing you type is sent anywhere.

Voice input is built in and also fully offline: it uses the Paraformer small model (FunASR, Apache-2.0,
converted by sherpa-onnx) bundled in the app, recognized on this phone. The Settings → Voice models page can
download two extra models (streaming Paraformer bilingual, streaming Zipformer small CTC) — that page is the
only place the app uses the network, only when you tap Download, and only to fetch model files.

## Important differences from HeliBoard

- **Fully offline.** This build has no internet permission except for the voice model download center
  (Settings → Voice models), which only fetches model files when you tap Download. Nothing you type is sent
  anywhere, and voice recognition itself never goes online.
- **Not on F-Droid or the Play Store.** Get APKs from this repository's releases or build it yourself.

## Building

You need JDK 21 and the Android SDK. Gradle downloads the SDK platform and NDK it needs (NDK 28.0.13004108).

```
make test       # unit tests; one class: make test T=ChineseComposerTest
make check      # unit tests and lint, what CI runs before building
make install    # optimized debug-signed build (app ID com.tuxun.keyboard.debug), installed and selected via adb
make release    # release build; signed if a key is configured, see below
make help       # all tasks
```

APKs are written to `app/build/outputs/apk/<build type>/` as `TuxunKeyboard_<version>-<build type>.apk`.
Avoid `debugNoMinify` for daily use: it is very slow.

To sign release builds, create a git-ignored `keystore.properties` in the repository root with `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`. CI (GitHub Actions, `.github/workflows/`) uses the secrets
`SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD` instead.

The fork's own tools are `tools/chinese` (builds the conversion dictionaries) and `tools/emoji_kitchen` (builds the
index of the roughly 165,000 known emoji pairs).

## License and credits

鯨魚鍵盤 is licensed like HeliBoard: under the [GNU General Public License v3.0](LICENSE). It is based on the
Apache 2.0 licensed AOSP keyboard ([license file](LICENSE-Apache-2.0)). The launcher icon is original artwork
made for 鯨魚鍵盤.

All credit for the keyboard itself goes to the developers and contributors of
[HeliBoard](https://github.com/HeliBorg/HeliBoard/graphs/contributors),
[OpenBoard](https://github.com/openboard-team/openboard) and the
[AOSP keyboard](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/), and to the projects HeliBoard
credits: [LineageOS](https://review.lineageos.org/admin/repos/LineageOS/android_packages_inputmethods_LatinIME),
[Simple Keyboard](https://github.com/rkkr/simple-keyboard), [Indic Keyboard](https://gitlab.com/indicproject/indic-keyboard)
and [FlorisBoard](https://github.com/florisboard/florisboard/).

Voice recognition runs on [Sherpa-ONNX 2.0.1](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0).
The built-in voice model is the FunASR Paraformer small model (Apache-2.0, see the original model card),
converted to ONNX/int8 by sherpa-onnx — attribution and the full license chain are in
`app/src/main/assets/voice-model/NOTICE.txt`.
