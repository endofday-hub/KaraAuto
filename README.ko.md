# KaraAuto

[English](README.md) | **한국어**

[GitUpGitUp/auto-lyrics](https://github.com/GitUpGitUp/auto-lyrics)를 기반으로 개선한 Android Auto & 스마트폰 가사 앱입니다.  
**Android Auto 차량 화면 시인성**, **이전/다음곡 제어 안정화**, **한국어 노래 싱크 가사 지원**, **일본어·영어·한국어 오프라인 발음 표기(한글 발음 / 영문 로마자)**에 초점을 맞췄습니다.

![KaraAuto UI 미리보기 (목업)](docs/ui-preview.png)

> *참고: 위 이미지는 실제 XML 레이아웃과 `LyricsBitmapRenderer` 수치·색상 기반으로 렌더링한 UI 미리보기 목업이며, 실기기/차량 헤드유닛 촬영본이 아닙니다.*

## 다운로드

- **최신 APK (푸시 시 자동 업데이트)**: [`karaauto-latest.apk` 다운로드](https://github.com/endofday-hub/KaraAuto/releases/download/latest/karaauto-latest.apk)
- **전체 릴리즈 목록**: [GitHub Releases](https://github.com/endofday-hub/KaraAuto/releases) (`v2.1.0` 등)

---

## 기존 프로젝트 대비 주요 개선 사항

### 1. 이전곡 / 다음곡 무반응 문제 해결
**YouTube Music**, **YouTube / ReVanced**, **Apple Music**, **Spotify** 및 국내 음원 앱 환경에 맞춰 개선했습니다:
- `MediaListenerService`, `MediaTracker`, `LyricsBrowserService`가 **단일 활성 미디어 컨트롤러**를 공유하도록 통합.
- 재생 상태(`PLAYING`, `BUFFERING` 등), 주요 음악 앱 패키지 우선순위, `ACTION_SKIP_TO_NEXT/PREVIOUS` 지원 여부, 직전 재생 패키지(`lastMusicPackage`) 유지 기반의 점수형 세션 선택 로직 적용.
- `SessionCallback.onMediaButtonEvent()` 명시적 포워딩(`KEYCODE_MEDIA_NEXT`, `PREVIOUS`, `PLAY_PAUSE` 등) 및 `transportControls` 미지원 시 `dispatchMediaButtonEvent()` 키 이벤트 폴백 추가.
- 1.5초마다 `mediaSession.isActive = true`를 강제 호출해 미디어 버튼 포커스를 빼앗던 동작 제거.
- 스킵 직후 `STATE_SKIPPING_TO_NEXT/PREVIOUS` 피드백(350ms) 추가 및 트랙 전환 디바운스 단축(`600ms → 250ms`).
- **폰 메인 화면**과 **퍼포먼스 모드**에도 `이전곡 / 재생·일시정지 / 다음곡` 컨트롤 바 추가.

### 2. Android Auto & 폰 가사 화면 확대
- **Android Auto 표시 모드 3종** (설정에서 즉시 전환):
  - **`대형 카드` (`art_overlay`, 기본값)**: 분할화면(Coolwalk 내비 + 음악)과 전체화면에서 가장 큰 영역을 차지하는 `640×640` 앨범아트 비트맵에 **이전 / 현재 / 다음 가사**(노래방 강조·발음/번역 포함)를 고대비 큰 폰트로 직접 렌더링하고, 제목 영역(Title-Swap)에도 현재 가사를 표시합니다.
  - **`제목 가사` (`title_swap`)**: 원본 앨범아트를 유지하고 큰 제목 영역에 현재 가사, 부제목에 다음 가사/발음/곡 정보를 표시합니다.
  - **`기본형` (`classic`)**: 기존과 동일하게 제목에 곡명, 부제목에 현재 가사를 표시합니다.
- 브라우즈 목록의 `PAD_WIDTH = 60` 공백 패딩 제거, 기본 표시 줄 수 확대(`3 → 5`), 상단 곡 정보 표시 ON/OFF 옵션 추가.
- **폰 메인 화면**: 상단 헤더 슬림화 및 설정/싱크 패널 기본 접힘으로 가사 영역 확대, 기본 폰트 `22sp`(최대 `42sp`), 현재 줄 **`1.35배` 볼드 강조**, `Layout.getLineForOffset()` 기반 정확한 중앙 자동 스크롤.
- **퍼포먼스 모드 (차량 거치용)**: 가로 전용 레이아웃(`res/layout-land/activity_performance.xml`) 추가, `autoSizeTextType` 대형 가사, 발음/번역 줄 표시, 화면 탭 시 나타나는 컨트롤/닫기 오버레이 적용.

### 3. 한국어 노래 가사 멀티 프로바이더 파이프라인
기본 우선순위: **`지니(Genie) → Musixmatch → LRCLIB → SyncLRC`** (`한국어 우선` / `해외·노래방 우선` 프리셋 및 개별 ON/OFF 지원)
1. **지니뮤직** (`GenieProvider`): 웹 검색 → 곡 길이 검증 → 공개 싱크 가사(`get_msl.asp` JSONP) 파싱.
2. **Musixmatch** (`MusixmatchProvider`): 비공식 데스크톱 게스트 토큰 자동 발급/캐시/갱신, 단어 단위 RichSync·싱크(JSON/LRC)·일반 가사 파싱, CAPTCHA/차단 감지 시 서킷 브레이커 작동.
3. **LRCLIB** (`LrcLibProvider`): 한/영 아티스트·제목 변형 후보로 다중 검색.
4. **SyncLRC** (`SyncLrcProvider`): 최종 폴백 소스.

추가 개선:
- **`PLAIN_ONLY → FOUND` 업그레이드**: 앞선 소스에서 비싱크 가사만 반환되면 임시 보관 후 다음 소스에서 싱크 가사를 계속 탐색.
- **서킷 브레이커**: 비공식 API가 연속 실패·차단될 경우 일정 시간(10~15분) 건너뛰어 폴백 속도 유지.
- **국내 음원 및 YouTube/ReVanced 메타데이터 정제** (`MetadataCleaner.resolveTrackPair`, `buildQueryVariants`): `아이유(IU)` 한/영 병기 분리, 유튜브 패턴(`아티스트 - 곡명`, 1theK `아티스트 _ 곡명`, `아티스트 '곡명'`, `아티스트「곡명」`, `- Topic`·`1theK`·`Stone Music`·`HYBE LABELS` 채널명 정리), `(Feat. ...)`, `(Prod. ...)`, `[Official MV]`, `(Inst.)`, 음질 태그 제거.
- **캐시 스키마 v2** (`LyricsCache`): 32비트 `hashCode()` 대신 SHA-256 키 사용, 싱크 가사 14일 / 비싱크 가사 6시간 TTL.

### 4. 오프라인 발음 표기 & 의미 번역
**설정(⚙) → `보조 줄 (발음 · 번역)`** 에서 4가지 모드를 1탭으로 전환할 수 있습니다:
- **`한글 발음`** (일본어·영어 → 한글, 오프라인):
  - **일본어**: [Kuromoji IPADIC](https://github.com/atilika/kuromoji) (`0.9.0`)으로 한자를 가타카나 독음으로 분석한 뒤 한글 발음으로 변환 (`愛してる → 아이시테루`).
  - **영어**: 내장된 [CMU 발음 사전](https://github.com/cmusphinx/cmudict) (`assets/cmudict.dict.gz`, ARPAbet 음소 → 한글) + 자주 쓰이는 가사 단어 보정(`love→러브`, `night→나이트`, `tonight→투나잇`, `music→뮤직`) + 규칙 기반 폴백.
- **`영문 발음`** (한국어·일본어 → 로마자, 오프라인, 해외/미국 사용 시 유용):
  - **한국어**: 연음·구개음화·비음화·유음화·격음화를 반영한 로마자 표기 (`음악→eumak`, `같이→gachi`, `합니다→hamnida`, `좋다→jota`).
  - **일본어**: Kuromoji + 헵번 로마자 (`愛してる → aishiteru`).
- **`의미 번역`**: Google ML Kit 온디바이스 번역 (`한국어` / `영어` 선택, 원문 언어와 같으면 자동 생략).
- **`끄기`**: 원문 가사만 표시.

> 혼합 가사(`사랑해 tonight`, `愛してるよ Tonight`)도 줄 내 문자 종류를 구간별로 판별해 필요한 부분만 자연스럽게 변환합니다.

---

## 빌드 및 테스트

### 요구 환경
- JDK 17
- Android SDK (`compileSdk 35`, `targetSdk 34`, `minSdk 26`)
- Gradle 8.11.1

### 실행 명령
```bash
# 단위 테스트 실행 (6개 스위트 / 24개 테스트)
gradle testDebugUnitTest

# 디버그 APK 빌드
gradle assembleDebug
```

생성 경로: `app/build/outputs/apk/debug/app-debug.apk`

### 처음 사용 시 설정
1. 스마트폰에 APK를 설치합니다.
2. **KaraAuto**를 실행하고 **알림 접근 권한**을 허용합니다.
3. 사이드로드 앱을 Android Auto에 표시하려면:
   - **Android Auto** 설정 → **버전**을 10회 연속 탭해 개발자 모드 활성화.
   - **개발자 설정** → **알 수 없는 출처** 활성화.
4. YouTube Music, Apple Music, Spotify 등에서 음악을 재생합니다.

---

## 제한 사항 및 참고
- **비공식 API 변동성**: 지니뮤직·Musixmatch는 공식 공개 가사 API가 아니므로 서비스 정책 변경에 따라 일시적으로 막힐 수 있습니다. 설정의 개별 토글과 서킷 브레이커로 LRCLIB/SyncLRC에 자동 폴백됩니다.
- **APK 용량**: Kuromoji 사전 + CMU 발음 사전 + ML Kit 포함으로 디버그 APK가 약 89MB입니다.
- **번역 모델 다운로드**: `의미 번역` 모드는 언어 조합별 첫 실행 시 ML Kit 모델을 다운로드합니다(인터넷 필요). `한글 발음` / `영문 발음`은 **100% 오프라인**으로 즉시 동작합니다.

---

## 출처 및 라이선스
- 기반 프로젝트: [GitUpGitUp/auto-lyrics](https://github.com/GitUpGitUp/auto-lyrics) (MIT License)
- 지니 가사 엔드포인트 참고: [J0R6IT0/navidrome-lyrics-plugin](https://github.com/J0R6IT0/navidrome-lyrics-plugin), [Slyyxp/rsack](https://github.com/Slyyxp/rsack)
- 일본어 형태소 분석: [Kuromoji IPADIC](https://github.com/atilika/kuromoji) (Apache 2.0)
- 영어 발음 사전: [CMU Pronouncing Dictionary](https://github.com/cmusphinx/cmudict) (BSD 2-Clause)
