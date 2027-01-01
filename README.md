<div align="center">

<img src="docs/assets/aurora-paper.svg" alt="Aurora logo" width="96" height="96">

# Aurora Music Player

**A free, open-source music player for Android, Windows and Linux. It plays your own files, your music servers and your streaming services, and lets you tune the sound as much as you like.**

[![Latest release](https://img.shields.io/github/v/release/nessli420/aurora?style=for-the-badge&color=ff2e7e&labelColor=1b1418&label=release)](https://github.com/nessli420/aurora/releases/latest) [![Downloads](https://img.shields.io/github/downloads/nessli420/aurora/total?style=for-the-badge&color=1b1418&labelColor=1b1418&label=downloads)](https://github.com/nessli420/aurora/releases) [![Stars](https://img.shields.io/github/stars/nessli420/aurora?style=for-the-badge&color=1b1418&labelColor=1b1418)](https://github.com/nessli420/aurora/stargazers) [![License: Apache 2.0](https://img.shields.io/badge/license-Apache%202.0-1b1418?style=for-the-badge&labelColor=1b1418)](LICENSE)

[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](https://github.com/nessli420/aurora/releases/latest) [![Windows 10/11](https://img.shields.io/badge/Windows-10%20%7C%2011-0078d4?style=flat-square&logo=windows&logoColor=white)](https://github.com/nessli420/aurora/releases/latest) [![Linux beta](https://img.shields.io/badge/Linux-beta-f7b733?style=flat-square&logo=linux&logoColor=black)](https://github.com/nessli420/aurora/releases/latest) [![macOS experimental](https://img.shields.io/badge/macOS-experimental-8e8e93?style=flat-square&logo=apple&logoColor=white)](docs/macos.md) [![Kotlin](https://img.shields.io/badge/Kotlin-Compose-7f52ff?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org) [![Discord](https://img.shields.io/badge/Discord-join-5865f2?style=flat-square&logo=discord&logoColor=white)](https://discord.gg/zrxXejkywP) [![Website](https://img.shields.io/badge/auroraplayer.lol-website-ff2e7e?style=flat-square)](https://auroraplayer.lol)

[**Download**](https://github.com/nessli420/aurora/releases/latest) · [Website](https://auroraplayer.lol) · [All features](https://auroraplayer.lol/features/) · [Screenshots](#screenshots) · [Build from source](#build-from-source) · [Report a bug](https://github.com/nessli420/aurora/issues/new/choose) · [Discord](https://discord.gg/zrxXejkywP)

<img src="docs/readme/hero.png" alt="Aurora on a phone, a tablet and a Windows desktop" width="100%">

</div>

## What is Aurora?

Aurora is one app for all the music you listen to. It plays the files on your device, connects to Navidrome, Subsonic, Jellyfin and Plex servers, and streams from YouTube Music, SoundCloud, Apple Music and Green Music App. You can keep these apart or merge them into one library, where each song plays from the best copy you have.

If you care about sound, there's a 64-bit audio engine with a parametric EQ, effects, headphone corrections and bit-perfect output to USB DACs. If you don't, you can leave all of it alone and just press play.

There's no Aurora account, no ads and no tracking.

### At a glance

- One library for your files, servers and streaming services
- Lyrics that light up word by word
- An AI DJ and AI playlists that run on your own device
- An Explore page made from what you listen to
- Downloads, offline mode, podcasts, audiobooks and internet radio
- Graphic and parametric EQ, plus a 16-stage effects rack
- Corrections for 5,057 headphones and 1,083 speakers, based on measurements
- Bit-perfect output to USB DACs at up to 384 kHz, and native DSD
- Listening stats and recaps that stay on your device
- Five interface styles, tablet layouts and 17 languages

## Screenshots

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/readme/phone-home.png" alt="Aurora home screen with merged sources" width="200"><br><sub>Home</sub></td>
    <td align="center" width="25%"><img src="docs/readme/phone-player.png" alt="Aurora Now Playing screen" width="200"><br><sub>Now Playing</sub></td>
    <td align="center" width="25%"><img src="docs/readme/phone-lyrics.png" alt="Word-by-word lyrics in Aurora" width="200"><br><sub>Lyrics</sub></td>
    <td align="center" width="25%"><img src="docs/readme/phone-sources.png" alt="Library and sources settings with Merge all sources" width="200"><br><sub>Sources</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/readme/phone-equalizer.png" alt="Aurora equalizer" width="200"><br><sub>Equalizer</sub></td>
    <td align="center"><img src="docs/readme/phone-signal-path.png" alt="Signal Path report" width="200"><br><sub>Signal Path</sub></td>
    <td align="center"><img src="docs/readme/phone-ai-dj.png" alt="AI DJ playing a set" width="200"><br><sub>AI DJ</sub></td>
    <td align="center"><img src="docs/readme/phone-stats.png" alt="Listening statistics" width="200"><br><sub>Statistics</sub></td>
  </tr>
</table>

<table>
  <tr>
    <td align="center" width="50%"><img src="docs/readme/tablet-player.png" alt="Aurora on a tablet in landscape with the lyrics panel" width="100%"><br><sub>Tablet</sub></td>
    <td align="center" width="50%"><img src="docs/readme/desktop-player.png" alt="Aurora desktop app on Windows" width="100%"><br><sub>Windows</sub></td>
  </tr>
</table>

<details>
<summary>Interface styles</summary>

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/readme/theme-aurora.png" alt="Aurora style" width="200"><br><sub>Aurora</sub></td>
    <td align="center" width="25%"><img src="docs/readme/theme-retro.png" alt="Retro hi-fi style" width="200"><br><sub>Retro hi-fi</sub></td>
    <td align="center" width="25%"><img src="docs/readme/theme-aero.png" alt="Aero style" width="200"><br><sub>Aero</sub></td>
    <td align="center" width="25%"><img src="docs/readme/theme-liquid-glass.png" alt="Liquid Glass style" width="200"><br><sub>Liquid Glass</sub></td>
  </tr>
</table>

</details>

## Download

| Platform | File | Needs |
| --- | --- | --- |
| Android phone or tablet | `Aurora-<version>.apk`, from 4.3.0 on `Aurora-<version>-universal.apk` | Android 8.0 or newer, 64-bit |
| Windows | `.exe` or `.msi` installer | Windows 10 or 11, x64. Java is included. |
| Linux (beta) | `.deb`, `.rpm` or AppImage, each in a zip | x86_64, glibc 2.35 or newer. Java is included. |
| macOS (experimental) | Build it yourself, see [docs/macos.md](docs/macos.md) | macOS 12 or newer, Apple silicon or Intel |

You can get the Android, Windows and Linux files from the [latest release](https://github.com/nessli420/aurora/releases/latest).

- **Android:** open the APK and allow installs from your browser if your phone asks. After that, Aurora updates itself from GitHub.
- **Windows:** the installers aren't code-signed yet, so SmartScreen may ask you to confirm the first time.

Aurora isn't on Google Play, and there's no iOS version.

<details>
<summary>Installing on Linux</summary>

| Package | Install |
| --- | --- |
| Debian, Ubuntu and derivatives | `sudo apt install ./aurora_<version>_amd64.deb` |
| Fedora | `sudo dnf install ./aurora-<version>-1.x86_64.rpm` |
| openSUSE | `sudo zypper install ./aurora-<version>-1.x86_64.rpm` |
| Any distribution | `chmod +x Aurora-<version>-x86_64.AppImage`, then run it. If it won't start, install your distribution's FUSE package or add `--appimage-extract-and-run`. |

Media keys work through MPRIS. Aurora saves your server passwords in your keyring (GNOME Keyring, KWallet or another Secret Service). Without a keyring, you have to sign in again each time you open the app.

For exclusive output, pick the sound card itself under Output device, not the PipeWire or PulseAudio entry.

</details>

## Sources

| Source | What you need | In the merged library |
| --- | --- | --- |
| Music on this device | Just the files | Yes |
| Navidrome, Subsonic, OpenSubsonic | Server address, username and password | Yes |
| Audiobookshelf | Server address and account API key | Yes |
| Jellyfin | Server address, then a username and password or Quick Connect | Yes |
| Plex | Server address and an [X-Plex-Token](https://support.plex.tv/articles/204059436-finding-an-authentication-token-x-plex-token/) | Yes |
| YouTube Music | No account to browse and play, a Google account for likes and playlists | As its own view |
| SoundCloud | No account to browse and play, a SoundCloud account for likes, comments and playlists | As its own view |
| Apple Music | No account to browse and play, an Apple ID with a subscription for your library and synced lyrics | As its own view |
| Green Music App | A free or paid account. You don't need Premium or an API key. | As its own view |
| Extensions (Android) | A compatible extension app. Its library is read-only. | No |

### Merging your sources

Turn on **Merge all sources** in Settings, under Library & sources. Songs you have in more than one place then show up once, and Aurora plays the best copy it can reach: a file on your device first, then a download, then a server. If you own a song that you find on a streaming service, your own copy plays.

Likes, playlist edits and play history still go back to the source each song came from. The [merge guide](https://auroraplayer.lol/features/#merge) covers the details.

You can also hide a song or block an artist across every source. They're grayed out in lists, skipped during playback and taken out of the queue.

### About the streaming services

The YouTube Music, SoundCloud, Apple Music and Green Music App integrations are unofficial. If a service changes something on its side, it can stop working in Aurora until there's an update.

Aurora never gets audio from Apple Music or Green Music App. Songs you play there come from your own copy or from a matching recording, usually on YouTube.

The streams are lossy. To hear the best copy of a song, turn on **Best Quality Streams** in Settings, under Playback & Quality. Aurora then looks for the artist's own upload on Audius, or on SoundCloud if you have Go+, before it goes to YouTube.

## Features

This is a selection. You can search the full list on [auroraplayer.lol/features](https://auroraplayer.lol/features/).

### Library and playback

Browse by album, artist, folder or playlist, or let smart playlists fill themselves. Playback is gapless, with crossfade if you want it, and each account keeps its own queue. When the queue runs out, Autoplay carries on with similar songs. You can also switch a song to another source's copy without losing your place.

Aurora can import playlists from other services or from files, find duplicates, fix tags and split single-file albums that come with a `.cue` sheet.

### Explore and search

Explore is a map of the artists you play and the ones next to them. It also has songs you've never played, new albums, and trails that lead from one artist to the next. It's made from your own listening and asks all your sources, merged or not. YouTube Music, SoundCloud and Apple Music are asked even when you aren't signed in, and you can switch each source off.

You can search by genre, year, length or a line from the lyrics. Results from your library appear as you type, even if you make a typo.

### Audiobooks, podcasts and radio

Listen to the audiobooks and podcasts on your own Audiobookshelf server. Both get a shelf on Home. You'll find chapters under **⋮ → Chapters**, and you can mark a book or episode as finished. Podcasts and audiobooks resume where you left off.

Stations you set up in Navidrome or OpenSubsonic are under **Radio → Server Stations**. If a station sends titles, you see the song and artist.

### Lyrics

Synced lyrics come from your server, the music file or a `.lrc` next to it, Apple Music, Green Music App or LRCLIB, and are highlighted word by word where the timing is available. If your sources are merged, a song from one can use lyrics from another.

On Android, Follow vocals listens to the song and times each word to the singing. Lyrics can also be translated on the device.

### AI on your device

The AI DJ puts together sets from your listening history and talks between songs. You can ask it for music by voice or text. You can also describe a playlist, and Aurora builds it from songs in your library.

The language model, speech recognition and natural voice are optional downloads. They run on your device. Only the artists and search words in your request are looked up in your sources.

### Sound

- Up to 64 bands in each equalizer, and 256 across the whole effects rack
- Headphone corrections from AutoEQ, squig.link or your own REW measurements
- Impulse responses, and a reverb with a Concert mode that places you in a venue
- Blind ABX tests to compare the original, your sound and your presets
- Presets that switch on with a certain DAC or pair of headphones

### Output

On Android, Direct mode sends music straight to your USB DAC without effects or software volume, and the phone's volume buttons control the DAC's hardware volume. On desktop, exclusive mode does the same through WASAPI on Windows and ALSA on Linux. Signal Path shows what happens to the sound on the way out.

DSF and DFF files and SACD images play on Android and on the desktop. Android can send DSD to a USB DAC as native DSD or DoP: the FiiO KA13 has been tested up to DSD256, and rates up to DSD1024 are an experimental option. The desktop app converts DSD to PCM. On Windows and Linux, DoP up to DSD256 can be turned on for exclusive mode, but it hasn't been tested with a DAC yet. [Audio formats](docs/audio-formats.md) has the details.

You can also play on other devices with Chromecast, DLNA or Aurora Connect.

On Windows, Ctrl + Alt + ↑ and ↓ can change Aurora's volume from any app. You can turn this on in Settings.

### Listening history

See recaps from a single day to all time, a heatmap of the hours you listen, badges and images you can share. All of it stays on your device. If you want, Aurora can scrobble to Last.fm or ListenBrainz and show what's playing on Discord.

### Copying to another device

Under Remote in Settings you can send playlists, likes, history and statistics to another Aurora on the same network, or get them from it, without duplicates. If a song's file isn't on the other device, it plays a match from another source.

### Themes and layouts

Choose between five interface styles (Aurora, Paper, Retro hi-fi, Aero and Liquid Glass) in light, dark or black, with your own accent color or Material You. There are also five layouts (Classic, Spotlight, Console, Drift and Cover). Pick one for the whole app, or a different one for each part, such as the player, the album pages or the settings. There are 31 visualizers, tablet layouts with side panels, and 17 languages, including Arabic and Urdu.

### Only on Android

Chromecast and DLNA, Direct USB output, Follow vocals, lyric translation, widgets, Music Haptics, Android Auto, alarms and extensions aren't in the desktop app.

## FAQ

<details>
<summary>Is Aurora a Navidrome or Jellyfin client for Android?</summary>

Yes, and it works with Plex and any Subsonic or OpenSubsonic server too, on Android, Windows and Linux. You can use one server or several, and merge them with the music on your device.
</details>

<details>
<summary>Does it support bit-perfect playback?</summary>

Yes. On Android you need a USB DAC and Direct mode, and on Windows and Linux you turn on exclusive output. Signal Path tells you whether the audio reached the output unchanged, or that it couldn't check.
</details>

<details>
<summary>Do I need an account or an API key?</summary>

No, Aurora has no accounts of its own. You sign in to your servers with your usual login, and YouTube Music, SoundCloud and Apple Music play without signing in. Only Green Music App needs an account. Songs you like as a guest are kept on your device until you sign in.

Last.fm, ListenBrainz and AcoustID are optional and use your own keys.
</details>

<details>
<summary>Does it work with Spotify?</summary>

Yes. Aurora calls its Spotify source Green Music App. Sign in to see your library, playlists and synced lyrics. You don't need Premium or an API key. The audio comes from your own copy or a matching recording, usually on YouTube.
</details>

<details>
<summary>Is it free?</summary>

Yes. There are no ads, subscriptions or analytics, and the code is open source under the Apache 2.0 license.
</details>

<details>
<summary>Why isn't it on Google Play?</summary>

Releases are published on GitHub instead. You install the app once, and it updates itself from there.
</details>

## Build from source

<details>
<summary>Requirements and commands</summary>

You need JDK 21, Android SDK 35 (compileSdk 36), NDK 27.0.12077973 and CMake 3.22.1. Use the Gradle wrapper that comes with the project.

```bash
git clone https://github.com/nessli420/aurora.git
cd aurora
./gradlew :app:assembleDebug        # Android APK in app/build/outputs/apk/debug/
./gradlew :desktop:run              # run the desktop app
./gradlew :desktop:packageDistributionForCurrentOS   # MSI and EXE on Windows
./gradlew :desktop:packageDeb :desktop:packageRpm :desktop:packageAppImage   # Linux
desktop/packaging/mac/build.sh run   # macOS, see docs/macos.md
```

If Android Studio hasn't done it for you, set `sdk.dir` in `local.properties`. To build only the desktop app, without the Android SDK, add `-Paurora.desktopOnly=true`.

- **Windows:** use `gradlew.bat`. For the desktop app you also need Visual Studio 2022 Build Tools with the C++ workload.
- **Linux:** you need a vendor JDK such as Temurin, a C++ compiler, CMake and the ALSA headers.

To run the tests:

```bash
./gradlew :core:test :desktop:test :app:testDebugUnitTest
```

The Android app is in `app/`, the desktop app in `desktop/`, the code they share in `core/` and the native audio code in `native/`.

</details>

## Contributing

Bug reports, fixes, translations and ideas are welcome. You can open an [issue](https://github.com/nessli420/aurora/issues/new/choose) or talk to us on [Discord](https://discord.gg/zrxXejkywP). If you want to change the code, read [CONTRIBUTING.md](CONTRIBUTING.md) first. When you report an audio problem, include your device, your DAC and the Signal Path report. For other problems, record what happens under Diagnostics in Settings and attach the log. It leaves out logins, server addresses and file names.

## Credits and license

Aurora is licensed under [Apache 2.0](LICENSE). Third-party code and models keep their own licenses.

<details>
<summary>Third-party projects</summary>

- [decent-player](https://github.com/Ma145/decent-player) provides the USB audio libraries ([notices](decent/NOTICE.md)).
- [libFLAC](https://github.com/xiph/flac), [Chromaprint](https://github.com/acoustid/chromaprint) with KissFFT, [Jellyfin's FFmpeg decoder](https://github.com/jellyfin/jellyfin-androidx-media) and [JAudiotagger](https://github.com/Adonai/jaudiotagger) handle decoding, fingerprints and tags.
- DST decoding derives from Peter Ross's FFmpeg decoder through DSD-Nexus ([notice](app/src/main/cpp/dst/NOTICE.md)).
- [tonearm](https://github.com/nessli420/tonearm) finds songs, videos and comments on YouTube. You can switch to [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) in Settings.
- [MusicBrainz](https://musicbrainz.org) and the [Cover Art Archive](https://coverartarchive.org) provide metadata and artwork.
- Vocal separation uses Ultimate Vocal Remover's model on ONNX Runtime ([attribution](docs/vocal-separation-attribution.md)).
- AI features run on [llama.cpp](https://github.com/ggml-org/llama.cpp) with the optional Qwen3.5 0.8B model, [whisper.cpp](https://github.com/ggml-org/whisper.cpp) with the optional Whisper base model, and the optional Supertonic 3 voice (OpenRAIL-M, use restrictions apply) on ONNX Runtime ([attribution](docs/ai-dj-attribution.md)).
- Liquid Glass uses Kyant's [backdrop and shapes libraries](https://github.com/Kyant0/AndroidLiquidGlass).
- Built with Jetpack Compose, Media3 and [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform); the desktop app decodes with [FFmpeg](https://ffmpeg.org) (LGPL) through [JavaCPP](https://github.com/bytedeco/javacpp-presets).

</details>

Aurora is an independent project and isn't affiliated with any of the services or device makers named here.
