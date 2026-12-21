# KaraAuto

**English** | [한국어](README.ko.md)

An enhanced Android Auto & phone lyrics app forked/improved from [GitUpGitUp/auto-lyrics](https://github.com/GitUpGitUp/auto-lyrics).  
Built for **Android Auto glanceability**, reliable **Next/Previous transport controls**, **Korean lyrics coverage**, and **offline pronunciation guides** (Hangul & Romanization) for Japanese, English, and Korean songs.

![KaraAuto UI Preview (Mockup)](docs/ui-preview.png)

> *Note: The image above is a layout preview mockup rendered from the actual XML layouts and `LyricsBitmapRenderer` dimensions/colors, not a live head-unit screenshot.*

## Download

- **Latest APK (Auto-updated on push)**: [Download `karaauto-latest.apk`](https://github.com/endofday-hub/KaraAuto/releases/download/latest/karaauto-latest.apk)
- **All Releases**: [GitHub Releases](https://github.com/endofday-hub/KaraAuto/releases) (`v2.1.0` and newer)

---

## Key Improvements Over Upstream

### 1. Reliable Next / Previous & Media Transport Controls
Optimized for **YouTube Music**, **YouTube / ReVanced**, **Apple Music**, **Spotify**, and Korean streaming apps:
- Unified active session tracking across `MediaListenerService`, `MediaTracker`, and `LyricsBrowserService`.
- Priority scoring for active media controllers (playback state, preferred music packages, transport action flags, metadata presence, and retaining `lastMusicPackage` while paused so browsers don't steal focus).
- Explicit `onMediaButtonEvent()` forwarding (`KEYCODE_MEDIA_NEXT`, `KEYCODE_MEDIA_PREVIOUS`, `KEYCODE_MEDIA_PLAY_PAUSE`, etc.) plus `dispatchMediaButtonEvent()` fallback when `transportControls` actions are unsupported.
- Stopped repeatedly calling `mediaSession.isActive = true` every 1.5s to avoid stealing hardware/steering-wheel media button focus.
- Added transient `STATE_SKIPPING_TO_NEXT` / `STATE_SKIPPING_TO_PREVIOUS` visual feedback (350ms) and reduced track-change debounce (`600ms → 250ms`).
- Added compact **Previous / Play-Pause / Next** controls to both the Phone Main screen and Performance Mode overlay.

### 2. Larger, Glanceable Lyrics on Android Auto & Phone
- **Android Auto Display Modes** (configurable in Settings):
  - **Big Lyrics Card (`art_overlay`, default)**: Renders large, high-contrast **Previous / Current / Next** lyrics (plus optional karaoke highlight and pronunciation/translation line) directly onto a `640×640` album art bitmap (`LyricsBitmapRenderer`), paired with Title-Swap for maximum readability even on Coolwalk split-screen cards.
  - **Title-Swap (`title_swap`)**: Shows the current lyric line in the large title field and the next lyric/pronunciation/track info in the subtitle.
  - **Classic (`classic`)**: Keeps Track — Artist in the title and the current lyric in the subtitle.
- Cleaned up the Android Auto browse list (removed 60-char space padding, increased default window size from `3 → 5`, added optional header toggle).
- **Phone Main Screen**: Compact header bar, collapsible sync/settings panels for maximized lyrics height, default font size raised to `22sp` (up to `42sp`), current line scaled `1.35×` bold, and accurate centered auto-scrolling using `Layout.getLineForOffset()`.
- **Performance / Car-Mount Mode**: Added a dedicated landscape layout (`res/layout-land/activity_performance.xml`), auto-sized large text, secondary pronunciation/translation line, and a tap-to-toggle control/close bar.

### 3. Korean Lyrics Multi-Provider Pipeline
Fallback chain (configurable between **Korean First** and **Global First**, with individual toggles):
1. **Genie Music** (`GenieProvider`) — Korean search, duration check, and public timed lyrics (`get_msl.asp` JSONP).
2. **Musixmatch** (`MusixmatchProvider`) — Unofficial desktop API with guest token caching/renewal, RichSync (word-level karaoke), line-synced subtitles (JSON/LRC), plain fallback, and a CAPTCHA/block circuit breaker.
3. **LRCLIB** (`LrcLibProvider`) — Multi-variant query fallback (Korean/English artist & title variants).
4. **SyncLRC** (`SyncLrcProvider`) — Final fallback for karaoke/synced/plain lyrics.

Additional pipeline improvements:
- **Upgrade Strategy**: Keeps `PLAIN_ONLY` as a temporary fallback and continues checking later providers for synced (`FOUND`) lyrics.
- **Circuit Breaker**: Skips failing/rate-limited unofficial providers for a cooldown window (`10–15 min`) so fallback remains fast.
- **Korean & YouTube Metadata Cleaning** (`MetadataCleaner.resolveTrackPair`, `buildQueryVariants`): Splits dual Korean/English artist names (e.g., `아이유(IU)`), handles YouTube/ReVanced patterns (`Artist - Title`, 1theK `Artist _ Title`, `Artist 'Title'`, `Artist「Title」`, `- Topic` / `1theK` / `Stone Music` channels), and strips `(Feat. ...)`, `(Prod. ...)`, `[Official MV]`, `(Inst.)`, `(Remastered)`, and hi-res tags.
- **Cache v2** (`LyricsCache`): SHA-256 keys instead of 32-bit `hashCode()`, 14-day TTL for synced lyrics, 6-hour TTL for plain-only lyrics.

### 4. Offline Pronunciation Guides & Meaning Translation
Choose one secondary line mode in **Settings → 보조 줄 (발음 · 번역)**:
- **Hangul Pronunciation (`한글 발음`)** — Offline **Japanese (Kanji + Kana) & English → Hangul**:
  - Japanese uses [Kuromoji IPADIC](https://github.com/atilika/kuromoji) (`0.9.0`) to read Kanji into Katakana before converting to Hangul.
  - English uses a bundled compressed [CMU Pronouncing Dictionary](https://github.com/cmusphinx/cmudict) (`assets/cmudict.dict.gz`, ARPAbet phonemes → Hangul) with common lyric word overrides and a rule-based fallback.
- **English Romanization (`영문 발음`)** — Offline **Korean & Japanese → Romanized English**:
  - Korean applies Revised Romanization with common spoken phonological rules (liaison, palatalization, nasalization, liquid assimilation, aspiration — e.g., `같이 → gachi`, `합니다 → hamnida`, `좋다 → jota`).
  - Japanese uses Kuromoji + Hepburn Romaji.
- **Meaning Translation (`의미 번역`)** — Google ML Kit on-device translation (`Korean` or `English` target, automatically skips lines already in the target language).
- **Off (`끄기`)** — Original lyrics only.

---

## Project Structure

```text
app/src/main/java/com/autolyrics/
├── auto/
│   ├── LyricsBrowserService.kt      # Android Auto MediaBrowserService & transport proxy
│   └── LyricsBitmapRenderer.kt      # 640x640 high-contrast lyrics card renderer
├── media/
│   ├── MediaListenerService.kt      # Active media controller scoring & selection
│   └── MediaTracker.kt              # StateFlow, transport controls, lyrics & subtitle pipeline
├── lyrics/
│   ├── provider/
│   │   ├── LyricsProvider.kt        # Interface, HTTP client, circuit breaker, HTML decoder
│   │   ├── LyricsAggregator.kt      # Priority fallback & PLAIN -> SYNCED upgrade
│   │   ├── GenieProvider.kt         # Genie Music timed lyrics
│   │   ├── MusixmatchProvider.kt    # Musixmatch RichSync / synced / plain
│   │   ├── LrcLibProvider.kt        # LRCLIB multi-variant wrapper
│   │   └── SyncLrcProvider.kt       # SyncLRC wrapper
│   ├── pronunciation/
│   │   ├── KoreanRomanizer.kt       # Korean -> Revised Romanization (with phonological rules)
│   │   ├── JapaneseTransliterator.kt# Kuromoji Kanji/Kana -> Hangul & Romaji
│   │   ├── EnglishToHangul.kt       # CMU Dict ARPAbet -> Hangul
│   │   └── LyricsPronunciation.kt   # Mixed-script coordinator
│   ├── LrcParser.kt
│   ├── LyricsCache.kt
│   ├── LyricsTranslator.kt
│   └── MetadataCleaner.kt
├── MainActivity.kt                  # Phone UI & settings
└── PerformanceActivity.kt           # Full-screen portrait/landscape car-mount view
```

---

## Build & Test

### Prerequisites
- JDK 17
- Android SDK (`compileSdk 35`, `targetSdk 34`, `minSdk 26`)
- Gradle 8.11.1

### Commands
```bash
# Run unit tests (24 tests across 6 suites)
gradle testDebugUnitTest

# Build debug APK
gradle assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

### First-Time Setup on Phone / Android Auto
1. Install the APK on your Android device.
2. Open **KaraAuto** and grant **Notification Access** so it can detect and control active media players.
3. For sideloaded apps on Android Auto:
   - Open **Android Auto** settings → tap **Version** 10 times to enable Developer mode.
   - Open **Developer settings** → enable **Unknown sources**.
4. Play music in YouTube Music, Apple Music, Spotify, or another supported player.

---

## Limitations & Notes
- **Unofficial APIs**: Genie Music and Musixmatch endpoints are unofficial and may change, rate-limit, or block requests. Individual toggles and circuit breakers allow fast fallback to LRCLIB/SyncLRC.
- **APK Size**: Bundling Kuromoji IPADIC + CMU Dict + ML Kit increases the debug APK size (~89 MB).
- **Translation Model Download**: Meaning translation (`의미 번역`) downloads ML Kit language models automatically on first use for each language pair. Pronunciation modes (`한글 발음` / `영문 발음`) work 100% offline.

---

## Credits & License
- Based on [GitUpGitUp/auto-lyrics](https://github.com/GitUpGitUp/auto-lyrics) (MIT License).
- Genie endpoint reference: [J0R6IT0/navidrome-lyrics-plugin](https://github.com/J0R6IT0/navidrome-lyrics-plugin) and [Slyyxp/rsack](https://github.com/Slyyxp/rsack).
- Japanese morphological analysis: [Kuromoji IPADIC](https://github.com/atilika/kuromoji) (Apache 2.0).
- English pronunciation dictionary: [CMU Pronouncing Dictionary](https://github.com/cmusphinx/cmudict) (BSD 2-Clause).
