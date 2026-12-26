<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.webp" width="96" height="96" alt="MonoLauncher Logo" />

  <h1>MonoLauncher</h1>
  <p>Minimal, completely offline, distraction-free Android launcher.</p>

  <p>
    <a href="https://github.com/Zorax-Dev/MonoLauncher/stargazers"><img src="https://img.shields.io/github/stars/Zorax-Dev/MonoLauncher?style=flat-square&color=1F1E1B&labelColor=EEECE5" alt="Stars" /></a>
    <a href="https://github.com/Zorax-Dev/MonoLauncher/network/members"><img src="https://img.shields.io/github/forks/Zorax-Dev/MonoLauncher?style=flat-square&color=1F1E1B&labelColor=EEECE5" alt="Forks" /></a>
    <a href="https://github.com/Zorax-Dev/MonoLauncher/releases"><img src="https://img.shields.io/github/v/release/Zorax-Dev/MonoLauncher?style=flat-square&color=1F1E1B&labelColor=EEECE5" alt="Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPLv3-1F1E1B?style=flat-square&labelColor=EEECE5" alt="License GPLv3" /></a>
    <img src="https://img.shields.io/badge/Android-7.0%2B-1F1E1B?style=flat-square&labelColor=EEECE5" alt="Android 7.0+" />
  </p>
</div>

---

## Highlights

- **Completely offline** — no internet permission, no background network jobs, no ads or promotions.
- **Curbox included** — built-in distraction reducers (app & website blocker, Reels/Shorts blocker & counter, focus mode, grayscale, mindful messages, scheduled notifications, auto DND, urge surfing, sip & stretch) plus an interactive dot-art Usage dashboard.
- **19 theme modes** — matte paper light/dark plus authentic palettes with multi-color swatch previews; keeps your existing wallpaper on Home.
- **Fast & gesture-first** — text-only A–Z app drawer with a wave scrub strip, local search without auto-launch, and smooth gesture navigation.

## Build

Requires JDK 17 and Android SDK 36.

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

<details>
<summary><strong>Credits</strong></summary>

<br />

- **[Olauncher](https://github.com/tanujnotes/Olauncher)** by Tanuj and contributors — base launcher architecture and core functionality ([GNU GPLv3](LICENSE)).
- **[Curbox](https://github.com/curbox-app/curbox-android)** (`curbox-android`) — distraction reducers, Usage dashboard design, interactive halftone dot-art renderer, and ASCII art assets ([GPL-3.0-or-later](LICENSE)).
- **Palette data** — [colorcombinations.org](https://colorcombinations.org) (CC BY 4.0) and Sanzo Wada plate digitisation via [`mattdesl/dictionary-of-colour-combinations`](https://github.com/mattdesl/dictionary-of-colour-combinations) (MIT).

</details>
