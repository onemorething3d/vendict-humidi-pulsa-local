# Vendict Humidi Pulsa Local (VDT-SH05)

![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)
![Home Assistant](https://img.shields.io/badge/Home%20Assistant-Custom%20Integration-41BDF5?logo=homeassistant&logoColor=white)
![HACS](https://img.shields.io/badge/HACS-Custom-orange.svg)
![Android](https://img.shields.io/badge/Android-Jetpack%20Compose-3DDC84?logo=android&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.14+-3776AB?logo=python&logoColor=white)

**벤딕트 휴미디 펄사 가습기(VDT-SH05)**를 클라우드 없이 **로컬 Wi-Fi(LAN)와 블루투스(BLE)로 직접 제어**하는 통합 프로젝트입니다.
ESP-IDF `esp_local_ctrl`(`sec0` / `sec1` / `sec2`) 프로토콜을 Python으로 구현했으며, Home Assistant 통합 · Android 제어 앱 · Web Bluetooth 페이지 · CLI 도구를 함께 제공합니다.

[구성 한눈에 보기](#구성-한눈에-보기) · [주요 기능](#주요-기능) · [HA 설치](#home-assistant-설치) · [PoP 확인](#pop기기-비밀번호-확인) · [CLI 도구](#cli-도구--테스트)

---

## 구성 한눈에 보기

| 구성 | 경로 | 용도 |
| --- | --- | --- |
| **Home Assistant 통합** | `custom_components/vendict_pulsa/` | HA 자동화 · 대시보드 연동 (HACS 구조) |
| **Android 제어 앱** | `android/` | BLE/LAN 직접 제어, 배터리 예측, 커스텀 모드 |
| **Web Bluetooth 페이지** | `web/` | 앱 설치 없이 브라우저에서 바로 제어 (PWA) |
| **CLI & 검증 도구** | `tools/` | 기기 검색, PoP 추출, 제어 테스트, 가상 기기 |
| **동기화 서버 (선택)** | `sync-worker/` | 여러 기기 간 설정·배터리 학습 데이터 동기화 (Cloudflare Worker + D1) |

---

## 주요 기능

### Home Assistant 통합
- **클라우드 불필요**: 로컬 LAN 통신만으로 전원 · 분무량 · 무드등 · 부가 기능 제어
- **자동 발견 & 자동 재연결**: 같은 네트워크(또는 IoT VLAN)에서 기기를 자동 인식하고, 공식 앱과 번갈아 써도 끊긴 세션을 자동으로 복구
- **상태 & 연결 진단**: 배터리 잔량, 충전 여부, 물 부족 알림, 최근 통신 경로(`local` / `cloud`) 확인
- **선택적 클라우드 폴백**: 로컬 접속이 안 될 때만 클라우드 API로 폴백하도록 옵션 제공

### Android 제어 앱 (Kotlin · Jetpack Compose)
- **배터리 남은 시간 예측 & 자동 학습**: 사용·충전 전력과 감속 곡선을 백그라운드에서 기록·학습해 남은 시간을 예측하고 전용 기록 화면으로 시각화
- **커스텀 모드 & 나만의 색상**: 자주 쓰는 분무·무드등 프리셋을 직접 저장하고 색상 피커로 세부 조정
- **BLE 직접 제어 & 백그라운드 유지**: Wi-Fi 없이 블루투스로 제어하고 연결 유지 서비스와 상태 멈춤 감지·보정 지원
- **Wi-Fi 설정 & 저장소**: 앱에서 가습기 Wi-Fi 변경·프로비저닝 및 저장된 네트워크 목록 관리
- **기기 간 동기화 (선택)**: Cloudflare Worker + D1로 커스텀 모드, 색상, 연결 로그, 배터리 학습값 동기화
- **데모 모드 & 연결 로그**: 실기기 없이 체험 가능한 데모 모드와 트러블슈팅용 연결 기록 제공

### Web Bluetooth 페이지 & CLI
- 별도 앱 설치 없이 Chromium 기반 브라우저에서 Web Bluetooth로 바로 제어
- CLI에서 기기 검색(`discover`), 정보 확인(`info`), 값 변경(`set`), 실시간 감시(`watch`), 가상 기기 테스트 지원

---

## Home Assistant 설치

### 1. 통합 파일 설치

**방법 A — HACS (권장)**
1. Home Assistant → **HACS → 통합 → 오른쪽 위 `⋮` → 사용자 지정 저장소**
2. 저장소 `https://github.com/onemorething3d/vendict-humidi-pulsa-local`, 유형 **통합(Integration)** 추가
3. **Vendict Humidi Pulsa** 설치 후 Home Assistant **재시작**

**방법 B — 웹 터미널 (SSH 키 불필요)**
```bash
./scripts/install_to_ha.sh --serve
```
출력되는 한 줄 명령을 HA의 **Advanced SSH & Web Terminal**에 붙여넣고 재시작합니다.
(SSH 공개키가 등록되어 있다면 `./scripts/install_to_ha.sh --ssh`, 대상 지정: `HA_SSH="root@homeassistant.local"`)

### 2. 통합 추가
1. **설정 → 기기 및 서비스**에서 자동 발견된 **Vendict Humidi Pulsa** 카드를 선택합니다.
2. 자동 발견이 안 되면 **통합 추가 → "Vendict Humidi Pulsa"**에서 직접 입력합니다.
   - **호스트**: 가습기 IP 주소 *(공유기 DHCP 고정 IP 권장)*
   - **포트**: `8080`
   - **보안 방식**: `자동`
   - **PoP**: `sec1`/`sec2`일 때 입력 (`sec0`이면 비워둠)
3. 통합 **옵션**에서 폴링 주기(기본 15초, 5~300초)와 클라우드 폴백을 조정할 수 있습니다.

> [!NOTE]
> 기기는 로컬 세션을 **1개만** 유지합니다. 벤딕트 공식 앱이 로컬로 접속하면 HA 세션이 잠시 끊기지만, 다음 요청 때 자동으로 재핸드셰이크합니다.

---

## 제공 엔티티 (Vendict / VDT-SH05)

| 엔티티 | 제어 항목 | 비고 |
| --- | --- | --- |
| `switch.vendict_pulsa_power` | 전원 | ON / OFF |
| `number.…_mist_level_left` / `right` | 좌·우 분무량 | 기기 메타 범위 (기본 10–100, step 5) |
| `select.…_mist_channel` | 분무 채널 | 기기 `valid_strs` 기반 |
| `select.…_light_mode` | 무드등 모드 | 기기 `valid_strs` 기반 |
| `select.…_mist_preset` | 분무 프리셋 | 기기 `valid_strs` 기반 |
| `light.…_mood_light` | 무드등 통합 | 모드 + 밝기 + 색상(HS) |
| `switch.…_uv_sterilize` | UV 살균 | ON / OFF |
| `switch.…_battery_saver` | 배터리 절약 | ON / OFF |
| `sensor.…_battery` | 배터리 잔량 | `%` |
| `binary_sensor.…_charging` | 충전 상태 | 충전 중 여부 |
| `binary_sensor.…_water_low` | 물 부족 | 알림(`problem`) |
| `sensor.…_connection` | 연결 진단 | `local`/`cloud`, 핸드셰이크 횟수, 마지막 오류 |

---

## PoP(기기 비밀번호) 확인

먼저 PoP 없이 기기의 보안 방식(`sec_ver`)을 확인합니다. `sec_ver=0`이면 추출 과정이 필요 없습니다.

```bash
python3 -m venv .venv
.venv/bin/python tools/pulsa_cli.py discover
.venv/bin/python tools/pulsa_cli.py --host <DEVICE_IP> info
```

`sec_ver=1` 또는 `2`라면 아래 순서로 한 번만 추출하세요.

1. Mac/PC에서 `./scripts/capture.sh` 실행 → 화면에 표시된 IP · 포트(기본 `8888`) 확인
2. iPhone/iPad **설정 → Wi-Fi → (i) → 프록시 구성 → 수동** → 위 IP와 포트 입력
   - *Android 7 이상은 앱 설정상 사용자 CA를 신뢰하지 않으므로 iOS 사용을 권장합니다.*
3. Safari에서 `http://mitm.it` 접속 → 프로파일 설치 → **설정 → 일반 → 정보 → 인증서 신뢰 설정**에서 `mitmproxy` 완전 신뢰 켜기
4. 벤딕트 공식 앱 로그인 → 가습기 화면 진입 → 분무량·조명을 한 번씩 조작
5. PC에서 `Ctrl+C` → `pulsa.json`, `captures/nodes-*.json` 자동 생성 (권한 `600`)
6. 작업이 끝나면 폰 프록시를 **끔**으로 되돌리고 mitmproxy 프로파일을 삭제합니다.

> [!WARNING]
> 캡처는 벤딕트/RainMaker 호스트만 필터링합니다. 생성된 `pulsa.json`, `captures/`, `*.token` 파일에는 개인 기기 정보가 들어 있으므로 **절대 커밋하거나 공유하지 마세요.**

---

## CLI 도구 & 테스트

| 명령 | 설명 |
| --- | --- |
| `discover [--wait 5]` | 네트워크에서 `_esp_local_ctrl._tcp` 기기 검색 |
| `info` | `/esp_local_ctrl/version` 응답 및 핸드셰이크 확인 |
| `dump-props [--full]` | 프로퍼티 목록 · 타입 · 플래그 · 원본 값 출력 |
| `meta` | 기기 파라미터 메타 표 출력 |
| `get [--param P]` | 파라미터 현재 값 조회 |
| `set --param P --value V` | 값 변경 후 재확인 |
| `watch [--interval 5]` | 변경되는 값만 실시간 출력 |

```bash
# 실기기 제어 예시
.venv/bin/python tools/pulsa_cli.py --config pulsa.json --host <DEVICE_IP> set --param "Mist Level Left" --value 50

# 기기 없이 가상 기기로 연습
.venv/bin/python tools/fake_device.py --sec 2 --pop abcd1234 --port 18080
.venv/bin/python tools/pulsa_cli.py --host 127.0.0.1 --port 18080 --pop abcd1234 dump-props
```

## Android 앱 빌드

```bash
cd android && ./gradlew testDebugUnitTest assembleDebug
```

## 라이선스

[MIT License](./LICENSE)

> 포함 폰트 **Pretendard** (`android/app/src/main/res/font/`)는 [SIL Open Font License 1.1](https://github.com/orioncactus/pretendard)을 따릅니다.
