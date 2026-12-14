## 1.0.109 — 입력한 장소를 AI가 실제 네이버 후보와 대조

- 텍스트 장소 검색은 네이버 결과를 한 번에 멈춰 필터링하지 않고, 지역·진료과 검색어 변형을 모두 모아 중복을 제거한다.
- Gemini가 실제 네이버 후보의 이름·분류·주소만 대조한다. 네이버가 진료과를 일반 의원/병원으로만 분류한 후보도 지역이 일치하면 확정하지 않고 사용자 확인 목록에 포함한다.
- 같은 동네 이름이 여러 도시에 있으면 실제 후보 주소를 보여주고, 사용자가 장소를 확인한 다음에만 길찾기를 연다. AI가 후보 주소를 만들어내거나 확인 없이 길찾기를 시작하지 않는다.
- 빈 응답·API 오류는 이전의 “진료과를 찾지 못함” 단일 안내 대신, 결과 없음/주소 후보 확인/연결 실패 흐름으로 구분한다.
- 자동 업데이트 versionCode 1759: 현재 공개 안정 피드와 롤백 설치 코드 최대 1758보다 높다.
- 로컬 자동 검색·후보 해석·중복 제거 단위 테스트 통과; LDPlayer에서 실제 검색 후보가 화면에 나타나는지는 다음 설치 업데이트 후 확인한다.

## 1.0.108 — 지역·진료과 검색 재조회 보강

- NAVER 지역 검색 첫 5개 결과에서 요청 진료과가 확인되지 않으면, 요청한 지역과 진료과는 그대로 유지하고 검색어 순서를 바꾼 최대 두 번의 추가 검색을 수행한다. 진료과 분류와 주소가 검증된 결과만 보여준다.
- 검색 결과가 끝내 조건을 충족하지 못했을 때 안내를 분명히 하고, 시·구와 동네를 함께 검색할 수 있도록 문구를 고쳤다.
- 모의 NAVER 서버에서 첫 응답에 잘못된 진료과만 있을 때 다음 검색어가 전송되고, 맞는 병원 응답을 받아 선택 후보로 반환하는 통합 단위 시험을 추가했다.
- versionCode 1722.

## 1.0.100 — API 키 등록 상태를 간단히 표시

- 설정 화면에서 저장 여부를 구글 API 키 입력 완료, 네이버 API 키 입력 완료, 네이버 PW 키 입력 완료로 간단히 표시한다. 비어 있는 항목은 미입력으로 표시한다.
- 키 끝자리 표시는 제거하고, 전체 키는 계속 화면에 노출하지 않는다.
- versionCode 1678은 현재 안정 피드의 롤백 항목 최대 코드 1677보다 높게 설정했다.

## 1.0.099 — API 키 등록 상태만 표시

- 설정 화면에서 Gemini, NAVER Client ID, NAVER Client Secret의 저장 여부와 끝 4자리를 바로 표시한다.
- Gemini/NAVER 연결 확인 버튼을 제거해 키 상태 확인과 실제 API 연결 시험을 분리했다. 저장된 키를 다시 입력하지 않아도 등록 상태를 확인할 수 있다.
- Stable AutoUpdate 코드 1609와 롤백 설치 코드 1610–1642보다 높은 versionCode 1643으로 올렸다.

## 1.0.098 — API 설정 저장 확인

- 설정 화면에서 Gemini, NAVER Client ID, NAVER Client Secret의 저장 상태와 마지막 4자리를 확인할 수 있게 했다. 전체 키는 계속 가린다.
- Gemini 연결 확인은 모델 생성 없이 API 키로 모델 목록을 조회해 인증을 확인한다. NAVER 확인은 지역 검색 요청으로 인증과 검색 권한을 함께 확인한다.
- 키 입력란이 비어 있으면 저장된 값을 검사하고, 새 값을 입력했다면 입력값을 검사한다. 오류 원인을 설정 화면에 표시한다.

## 1.0.097 — 자동 업데이트 뒤 MA 재실행 수정

- 1.0.096 자동 업데이트는 LDPlayer에서 패키지 설치에는 성공했지만 MA가 다시 열리지 않았다. Android 로그에서 PackageInstaller가 receiver를 호출한 뒤 receiver가 다시 Activity를 띄우는 경로가 백그라운드 실행 제한에 막힌 것을 확인했다.
- 완료 콜백을 receiver relay에서 PackageInstaller가 직접 호출하는 비공개 UpdateStatusActivity로 변경했다. 그 Activity가 실제 설치 버전을 확인한 뒤 MA 화면을 연다. 기존 receiver는 이미 발급된 이전 버전 콜백 호환용으로 유지한다.
- 에뮬레이터 릴리스 게이트를 바꿔 설치 직전에 MA를 홈으로 보내 백그라운드 상태에서 설치·재실행을 확인한다. 성공은 설치 버전, callback Activity, MainActivity 재개 및 실행 프로세스가 모두 확인된 경우로 제한한다.
- 새 버전 코드는 1608로 올려 현재 공개 stable 롤백 카탈로그의 최대 설치 코드 1607보다 높게 했다.

## 1.0.096 — NAVER 401 앱 인증 출처 구분

- 실제 기기 검색에서 NAVER API HUB가 `Authentication information are missing`를 반환한 상황을 확인했다. MA에는 ID·Secret이 저장되어 요청까지 진행되므로, 오류 안내가 앱 저장/헤더 설정을 반복 확인시키지 않고 NAVER API HUB 지역 검색 권한이 켜진 동일 애플리케이션의 인증 정보인지 안내하도록 수정했다.
- AI·NAVER/CLOVA Voice 인증 정보와 NAVER API HUB 지역 검색 인증 정보를 구분해 안내한다. API 키나 서버 오류 원문은 화면에 표시하지 않는다.
- 누락 인증 응답의 안내 문구와 비밀값 비노출 회귀 테스트를 추가했다.

## 1.0.095 — 자동 업데이트 후 재실행 경로 수정

- Android 15 이상에서 PackageInstaller 완료 콜백을 앱 소유 receiver로 전달하고, receiver가 MA 시작 PendingIntent를 명시적인 background-launch 허용 옵션과 함께 실행하도록 변경.
- 재실행을 위해 `SYSTEM_ALERT_WINDOW` 권한을 요구하고 설정 화면을 띄우던 경로를 제거.
- 당시 격리 AVD가 MA 화면을 전경에 둔 채 통과했다. 이후 LDPlayer에서 1.0.096 설치 후 재실행이 실패하는 것이 확인되어, 이 결과만으로 백그라운드 재실행이 검증된 것으로 보지 않는다. 1.0.097에서 백그라운드 조건을 재현하는 릴리스 게이트로 교체.

## 1.0.094 — NAVER 401 원인 구분

- NAVER API HUB가 HTTP 401과 함께 반환하는 인증 응답을 읽어, 요청에서 인증 헤더가 누락된 경우와 키 쌍 또는 앱 권한이 거부된 경우를 구분한다. 원문 오류 본문이나 API 키는 화면에 표시하지 않는다.
- 설정 화면은 Client ID·Secret이 저장된 상태와 실제 지역 검색 권한 확인을 분리해 표시한다. 키가 저장된 것만으로 검색이 정상이라고 안내하지 않는다.
- 모의 HTTP 시험에서 공식 문서의 인증 정보 누락 응답과 잘못된 인증 응답을 각각 확인하고, 오류 본문에 포함된 임의 문자열을 사용자 화면에 노출하지 않는지 검사한다. 실제 NAVER 검색 성공으로 기록하지 않는다.

## 1.0.093 — 지역을 포함한 검색 예시

- 첫 화면 검색 예시를 `부산 금정구 서동 피부과`로 바꿔, 장소 종류뿐 아니라 시·구·동까지 입력하도록 안내한다. 지역과 진료과를 함께 확인하는 기존 후보 필터와 같은 형식이다.
- 제품 화면 테스트에서 검색 입력 예시가 실제로 표시되는지 확인한다.

## 1.0.092 — 장소 검색의 전체 시간 제한

- 검색 요청의 6초 연결 제한과 8초 응답 제한이 합산되어 화면의 12초 안내보다 늦게 끝날 수 있던 문제를 고쳤다. 이제 NAVER 요청과 본문 읽기 전체에 10초 제한을 적용해, 시간이 초과되면 오래된 요청이 재시도를 막지 않는다.
- 지연 응답 모의 서버로 전체 시간 제한을 검증했다. 한국어 검색어·자격 증명 헤더·후보 좌표 및 지역/진료과 필터·HTTP 401 분류 회귀 테스트도 포함해 `testDebugUnitTest` 24개 스위트, 150개 테스트가 통과했다.
- 에뮬레이터 UI에서는 첫 화면 2개 흐름과 NAVER 키가 없을 때 버튼 및 Enter 제출 각각의 안내/설정/지도 대체 경로를 확인했다. 실제 NAVER 후보 검색은 실 API 키가 있는 기기에서 확인해야 한다.

## 1.0.091 — 부산 지역 표현과 NAVER 요청 검증

- `부산에 있는 서동 피부과`, `부산에서 서동 피부과 찾아줘`처럼 지역명 뒤에 조사가 붙는 입력도 부산 지역으로 인식한다. 같은 서동 이름을 가진 다른 도시 후보는 선택 목록에서 제외한다.
- NAVER API 요청을 로컬 모의 서버로 검증할 수 있게 검색 클라이언트의 테스트 전용 주소 주입을 추가했다. 한국어 검색어 인코딩, Client ID·Secret 요청 헤더, JSON 후보·좌표 파싱, 진료과·주소 필터링을 실제 HTTP 왕복 테스트로 확인했다. HTTP 401과 응답 본문의 `errorCode=200`이 충돌하는 경우에도 실제 HTTP 상태로 인증 실패를 분류하는 회귀 테스트를 추가했다.
- `testDebugUnitTest` 통과. 모의 API 시험이며 실제 NAVER API 응답은 아니다. LDPlayer에 NAVER 키가 없으므로 실제 후보 검색은 아직 확인하지 않았다.

## 1.0.090 — 장소 후보의 지역·진료과 대조

- 입력한 지역과 진료과가 검색 결과의 주소·분류와 모두 맞는 후보만 선택 목록에 표시한다. 불일치하거나 확인할 수 없는 조건은 길찾기로 넘기지 않고 이유를 안내한다.
- 기존 1.0.089의 12초 대기 제한과 네이버 지도 직접 검색 대체 흐름을 유지한다.
- LDPlayer 앱을 1.0.079에서 서명·데이터를 유지한 채 1.0.090으로 올렸고, 첫 화면에 버전 1.0.090이 표시되는 것을 확인했다.
- LDPlayer에서 실제 화면을 통한 `부산 금정구 서동 피부과` 검색은 NAVER 자격 증명이 이 가상기기에 없어 실제 API 검색까지 진행되지 않았다. 기존 기기 테스트는 오류 대체 안내만 떠도 통과시키는 문제가 있어, 성공 판정을 실제 후보 표시로 한정하고 Client ID/Secret 누락을 명확한 차단 사유로 바꾸었다.
- 후보 필터 회귀 테스트는 같은 `서동 피부과`라도 부산 금정구 주소만 통과하고 대구 동구 후보는 제외하도록 강화했다. 단위 테스트 통과.
- LDPlayer에서 키 누락 상황의 사람 입력 흐름은 `부산 금정구 서동 피부과` 입력 → `NAVER 지역 검색 키가 설정되지 않았어요` 안내 → API 설정 및 네이버 지도 대체 버튼 표시까지 797ms에 확인했다. 최종 재검증에서 앱 창 누수나 치명적 예외는 없었다.
- 실 API 검색 테스트는 Client ID 누락에서 즉시 실패하도록 검증했다. 따라서 NAVER가 실제 후보를 반환한 성공으로 기록하지 않는다. LDPlayer에서 실 검색을 이어가려면 MA 설정에 NAVER API HUB Client ID와 Secret이 필요하다.

## 1.0.089 — 느린 장소 검색의 대기 제한

- 네이버 지역 검색이 12초 안에 응답하지 않으면 기다림 상태를 끝내고, 입력한 검색어를 네이버 지도에서 직접 찾는 선택지를 보여준다.
- 대기 제한 뒤 늦게 도착한 오래된 응답은 화면을 바꾸지 않으며 검색 버튼을 다시 사용할 수 있다. HTTP 연결/응답 제한도 줄였다.
- LDPlayer의 실제 ‘부산 금정구 서동 피부과’ 요청은 268ms 만에 HTTP 401을 반환했다. 인증 오류 안내와 지도 직접 검색 선택지가 화면에 표시됐다. API 후보 목록은 인증 거부로 나오지 않았다.
- 1.0.089 단위 테스트 및 LDPlayer instrumentation suite 32/32 통과. 실제 “부산 금정구 서동 피부과” 검색 요청은 239ms에 HTTP 401을 반환해 NAVER 인증/권한 조건에서 후보 조회가 중단됐다. 이 401을 성공으로 간주하지 않았다.

## 1.0.088 — 장소 검색 실패 시 네이버 지도 직접 검색 연결

- 네이버 지역 검색 API가 인증 오류를 반환해도 사용자가 입력한 원문 검색어를 네이버 지도 검색으로 넘길 수 있는 선택지를 제공한다. API 검색 결과를 얻지 못했을 때 이를 성공한 주소 검색으로 가장하지 않는다.
- HTTP 401은 응답 본문의 내부 코드(예: 200)를 HTTP 상태처럼 표시하거나, 헤더 누락으로 단정하지 않는다. Client ID·Secret 쌍, 요청 헤더, 지역 검색 권한을 함께 확인하도록 안내한다.
- 네이버 지도 URL Scheme의 검색 형식(`nmap://search?query=...&appname=...`)을 사용하고, 지도 앱이 없으면 설치 페이지를 안내한다.
- 단위 테스트에서 한국어 원문 검색어 인코딩과 인증 오류 안내를 확인한다. LDPlayer 실제 검색에서 401과 직접 검색 선택지를 확인했다. 지역 검색 API의 후보 목록은 인증이 통과하지 않아 확인되지 않았다.

## 1.0.087 — NAVER 장소 검색 인증 오류 진단

- NAVER 장소 검색이 HTTP 오류를 반환하면 응답 전체나 인증값을 노출하지 않고, 제한된 오류 코드와 상태별 조치 안내를 보여준다.
- HTTP 401, HTTP 403, 호출 한도 초과, 서버 오류를 구분해 안내한다. 401 원인은 인증 헤더 누락으로 단정하지 않고 가능한 설정 항목을 안내하도록 1.0.088에서 수정했다.
- LDPlayer에 서명 검증 후 적용했다. 입력한 ‘서동 피부과’ 검색 요청은 실제 NAVER 응답 HTTP 401로 실패했다. 후보 주소 및 길찾기는 이 버전에서 통과하지 못했다. 공개 배포 전 상태다.

## 1.0.086 — 문자로 장소 검색

- 첫 화면에서 문자 검색어를 받아 네이버 장소 검색 결과의 이름과 주소를 보여준다. 사용자가 고른 결과의 좌표로 네이버 지도 대중교통 길찾기를 연다.
- 검색에 Gemini 키나 마이크를 사용하지 않는다. 네이버 지도 앱이 없으면 설치 안내를 표시한다.

- 086을 LDPlayer에 서명 검증 후 적용하고, 실제 화면에서 ‘서동 피부과’를 입력해 검색했다. 네이버 지역 검색이 HTTP 401을 반환해 주소 결과와 길찾기는 통과하지 못했다. 공개 배포 전 상태다.

## LDPlayer 검증 — Gemini Live 응답 수신

- 연결 준비 신호를 20초 동안 받지 못한 시험에서 WebSocket 수신 코드를 확인했다. 텍스트 프레임만 처리했고 바이너리로 전달되는 UTF-8 JSON 응답을 읽지 않았다.
- 바이너리 응답을 같은 JSON 처리로 넘겼다. 085의 나머지 코드는 그대로 둔 서명 시험판을 LDPlayer에 적용했다.
- 저장된 Gemini 설정으로 한국어 테스트 음성 두 문장을 같은 연결에서 스트리밍했다. 첫 요리 질문과 두부를 언제 넣는지 묻는 후속 질문에 모두 응답해 통과했다. 전체 시험 38.034초이며 발화당 첫 음성 지연은 이 시험에서 측정하지 않았다. 물리 마이크 시험도 별도다.

## 다음 패치 — 공식 Gemini 앱 연결

- 메인 버튼에서 공식 Gemini 앱을 직접 연다. 앱 안에서 마이크 입력을 받아 Gemini API에 연결하던 메인 경로를 교체했다.
- Gemini 앱이 없는 기기에서는 Google Play 설치 페이지를 선택할 수 있다. Live 음성 대화는 공식 앱에서 시작한다.

## 1.0.085 (versionCode 1533) — 일반 음성 대화

- 일반 질문과 일상 대화가 앞뒤 맥락을 이어가도록 Gemini 지시를 수정했다. 길 안내 요청에만 장소 검색 도구를 사용한다.
- 음성 대화는 Gemini 키로 시작한다. 네이버 키는 장소 검색 요청 시에만 확인한다.

- 085 후보를 LDPlayer에 기존 앱 위로 설치하고 085 첫 화면을 확인했다. 공개 승격 시험은 시간 초과됐으며 이 설치는 자동 업데이트 시험으로 기록하지 않는다.

## 1.0.084 — Gemini Live 실시간 음성 모델 변경

- 082에서 발화 종료 뒤 응답이 오지 않았다. Google 개발자 포럼에도 3.8 Live에서 동일한 실시간 음성 신호 순서로 응답이 멈추는 사례가 보고됐다. MA의 실제 중단 원인은 추가 검증이 필요하다.
- 버튼을 누르는 동안 PCM을 스트리밍하는 방식과 수동 발화 시작·종료 신호를 유지하고 모델을 3.1 Flash Live Preview로 바꿨다.
- 확인 기준: LDPlayer에서 ‘서동에 피부과’ 발화 뒤 Gemini 음성 응답을 받고, 다음 발화에도 이어서 응답해야 한다.

## 1.0.083 (2026-12-12) — Gemini 응답 대기 멈춤 처리

- 082에서 입력 종료 뒤 ‘AI가 바로 답하고 있어요’가 계속 남는 사용자 제보를 바탕으로 응답 경로를 검토했다.
- 응답이나 도구 처리 완료가 오지 않으면 25초 뒤 끊긴 세션을 정리하고 다시 말할 수 있게 한다. 실제 답이나 오류를 대기 문구로 덮어쓰지 않는다.
- 버전 코드 1472. 배포와 실제 발화 검증은 별도 기록한다.

## 1.0.082 (2026-12-12) — 마이크 시작 오류 수정

- 재현: LDPlayer에 설치된 1.0.081에서 마이크 권한을 허용한 상태로 말하기를 길게 눌렀다. OkHttp URL 파싱 중 null 참조 오류가 표시됐고 녹음이 시작되지 않았다.
- 원인과 수정: HttpUrl에 wss 주소를 직접 넘겼다. HTTPS 주소로 요청을 만들고 OkHttp가 보안 WebSocket으로 연결하도록 수정했다. 커밋 cc1b204.
- 검증: 수정 후 Gradle 단위 테스트 통과. LDPlayer의 실제 녹음과 Gemini 응답은 확인 대기.
- 배포: 서명된 후보 1.0.082 (1443) 게시. 첫 승격 시 전용 AVD가 꺼져 있어 중단됐다.

- LDPlayer 적용 검증: 081을 띄워둔 상태에서 수동 실행이나 설치 없이 082로 올라갔다. 설치 완료 콜백과 MA 첫 화면 자동 재실행을 확인했다. 이어 말하기를 길게 누르자 '듣는 중…'이 표시됐다. 실제 발화에 대한 Gemini 응답은 이 시험 범위에 포함되지 않았다.

## 1.0.078 development (2026-12-08)

- Explicitly relaunch MA from the foreground PackageInstaller callback after a verified update, even when Android removed the previous MA task.
- Apply system-bar and display-cutout insets to the home layout, move the MA title clear of the top camera area, and keep the installed version visible beneath the English subtitle.
- Add callback regression coverage that requires MA to open with no existing task underneath the installer callback.
- Advance versionCode to 1337, above the current stable and rollback catalog maximum of 1336.

## 1.0.077 development (2026-12-08)

- Show the installed MA version beneath “Mother’s Assistant” on the home screen so the active build is immediately visible.
- Lower the MA brand block to clear the camera/status area on phones with a centered front camera.
- Advance versionCode to 1313, above the current rollback catalog maximum of 1312.

## 1.0.076 development (2026-12-08)

- Return from the installer callback by finishing it and restoring MA's existing task; avoid a second background launcher request that some Android/Samsung builds can drop.
- Verify the installed package version before clearing the staged update, then resume the prior MA task so Android recreates the updated MainActivity.
- Advance versionCode to 1290, above the current stable and rollback catalog maximum of 1289.

## 1.0.075 development (2026-12-08)

- Restore the 1.0.031/1.0.040 PackageInstaller callback flow: a transparent, no-history callback receives the system result, verifies the installed package, and opens a fresh MA launcher task after install.
- Grant PackageInstaller the Android-version-appropriate background activity launch mode, including `ALLOW_ALWAYS` on Android 16+.
- Add an emulator regression that applies an update from the app's own installer callback and requires the newly installed MA process to return to the foreground without a host-side launch.
- Set install versionCode to 1268, above the current stable and rollback catalog maximum of 1267.

## 1.0.074 development (2026-12-08)

- Open the MA screen as the PackageInstaller result callback itself so the updated app no longer depends on a second background activity launch that Android/Samsung can drop.
- Keep the old `UpdateStatusActivity` component as a compatibility subclass of the MA screen so installer sessions created by already-installed 1.0.073 builds can still return directly to MA.
- Update the direct callback and legacy-component instrumentation coverage; set install versionCode to 1247, above all previously published install and rollback codes.

## 1.0.073 development (2026-12-08)

- Keep the staged, verified package until the relaunched MA process checks PackageManager and acknowledges that its installed version is current; do not erase recovery state merely because `startActivity` returned.
- Retry the fresh-task relaunch a small bounded number of times when Android silently drops the background launch, while preserving the package for normal foreground retry if no acknowledgement arrives.
- Add an AVD instrumentation regression covering PackageInstaller success → fresh MainActivity launch → installed-version acknowledgement and staged-package cleanup.
- Keep the disposable AVD harness resilient to additional instrumentation tests instead of requiring a hard-coded test count.
- Set install versionCode to 1227, above every installable version in the current stable and rollback feed.

## 1.0.072 development (2026-12-08)

- Keep verified update packages eligible for automatic recovery instead of abandoning retries after three install attempts.
- Use a 10-minute exponential retry delay capped at six hours; active installer sessions, missing install permission, and terminal installer failures still prevent duplicate or unsafe retries.
- Add regression coverage for increasing retry delays, the six-hour ceiling, clock changes, legacy retry metadata, and recovery after repeated transient failures.
- Set install versionCode to 1208, above every installable version in the current stable and rollback feed.

## 1.0.071 development (2026-12-07)

- After PackageInstaller confirms a successful update, wait briefly for PackageManager to report the installed version, then launch a fresh MainActivity task and clear the old task so MA opens on the newly installed code.
- Retry the automatic relaunch for a bounded interval if Android is still reconciling the package or blocks the first launch attempt; retain the verified update state until the relaunch is accepted.
- Remove the legacy MainActivity path that opened Android's manual installer confirmation after an automatic update callback; keep the verified package staged for automatic retry instead.
- Add regression coverage for relaunching only after the installed version reaches the staged version.
- Set install versionCode to 1190, above every installable version in the current stable and rollback feed.

## 1.0.070 development (2026-12-07)

- Always request Android's no-user-action self-update path on Android 12+ instead of incorrectly treating `UPDATE_PACKAGES_WITHOUT_USER_ACTION` as a runtime permission grant. Android still enforces its own eligibility checks; eligible updates install without MA's confirmation prompt and return through the relaunch callback.
- Set install versionCode to 1173, above every installable version in the current stable and rollback feed.

## 1.0.069 development (2026-12-07)

- Keep an Android-verified update package staged when PackageInstaller requests user action instead of launching installer/settings UI; leave the update retryable for the scheduled updater.
- Isolate debug builds from the production emergency-update feed so emulator tests use only their injected test manifests.
- Add an instrumentation regression test for the pending-user-action callback and keep the AVD gate checking update staging and installer handoff.
- Set install versionCode to 1157, above the currently advertised mandatory recovery version.

## 1.0.068 development (2026-12-06)

- Restore MA's historical update-completion route: PackageInstaller returns to `UpdateStatusActivity`, which verifies the installed package, clears completed pending state, and relaunches `MainActivity`.
- Keep Android 14+ background-activity launch permission on the PackageInstaller callback so the historical relaunch path can run after MA is stopped during installation.
- Keep the AVD gate focused on the actual PackageInstaller callback and require the updated MA launcher to return to the foreground without a host-side launch.
- Add instrumentation coverage for the historical status-activity callback and Android 14+ background-launch option.
- Make the launch-update instrumentation check accept both valid Android states: unknown-source permission is still needed, or an installer session starts because permission was already granted.
- Set install versionCode to 1141, above every install version currently advertised in the stable and rollback feeds.

## 1.0.067 released (2026-12-06)

- Explicitly grant Android 15's `PackageInstaller` completion PendingIntent permission to reopen MA's launcher Activity after the app process is stopped during update installation.
- Extend the AVD update gate to require that MA returns to the foreground by its own installer callback after the package version changes; remove the host-side launcher tap that previously hid a failed relaunch.
- Add instrumentation coverage for the exact background-activity launch mode attached to the production installer callback.
- Set install versionCode to 1127, above every version currently advertised in the stable and rollback feeds.

## 1.0.065 (2026-12-05)

## 1.0.066 development (2026-12-05)

- Send PackageInstaller's result directly to MA's launcher Activity instead of routing through an Activity trampoline, so Android can reopen MA after the update completes.
- Verify the installed version with bounded retries before clearing the staged package; keep the verified package retryable if PackageManager updates its version report late.
- Add Android 14 instrumentation coverage for opening MA from a successful installer callback.
- Keep the AVD promotion gate compatible with the expanded instrumentation suite by accepting any nonzero successful test count instead of hard-coding one test.
- Add Gemini Live audio conversation support using streamed microphone PCM and direct spoken model replies; remove the extra place-selection round trip before the spoken destination confirmation.
- Set install versionCode to 1114, above the current GitHub stable feed's 1113.

## 1.0.065 development (2026-12-05)

- After Android verifies an AutoUpdate installation, reopen MA automatically without requiring the user to launch it again.
- Forward Android's own pending-install confirmation when the device requires it; keep the verified package and install session available until the system confirms success.
- Add regression coverage ensuring MA only reopens after PackageManager confirms the requested version was installed.

## 1.0.064 development (2026-12-05)

- Accept short but voiced replies such as an elderly user's brief “네”: reduce the minimum recorded PCM duration from 250 ms to 100 ms while retaining the sustained-signal filter that rejects taps and clicks.
- Add a 120 ms spoken-reply regression test to ensure short confirmations survive recording finalization.
- Make ordinary Android builds read their default version name and code from version.json so the test build matches the release baseline.
- Advance the local development baseline to 1.0.064/versionCode 1101, above the highest existing rollback install code.

## 1.0.063 development (2026-12-04)

- Keep the microphone release event responsive: finger-up now signals capture stop immediately, while AudioRecord stop/release and WAV finalization stay off the UI thread.
- Use short bounded audio reads so the final spoken samples are collected promptly after release without leaving capture running or blocking the button.
- When Gemini 3.8 Flash returns HTTP 503, retry once and automatically try the audio-capable Gemini 3.6 Flash fallback; on an audio timeout, move directly to the fallback with a bounded 30-second deadline instead of waiting through a second request to the same model. The recorded audio remains a direct audio input to Gemini.
- Add regression coverage for finger-up finalization, UI readiness after release, and parsing a recorded audio turn after the primary Gemini model returns 503.
- Advance the development baseline to 1.0.063 / versionCode 1090, above every install version currently listed for MA rollback.

## 1.0.062 development (2026-12-04)

- Recover the voice recorder cleanly if Android fails to start microphone capture, so a failed press cannot leave later presses stuck in a false recording state.
- Show live microphone input feedback while the button is held and reject digital silence before sending an empty recording to Gemini.
- Keep the "voice received" indicator visible through pauses in speech, and show that audio reached the AI before waiting for its answer.
- Drain and join the capture reader before releasing its device; avoid a tight loop if Android temporarily returns zero samples.
- Give Gemini audio replies a longer response window, use a low-latency thinking level for the short voice task, retry temporary server-busy responses with bounded backoff and retry one socket timeout.
- Show clear Korean guidance for microphone silence, slow AI responses, and unavailable internet instead of leaving the user with a dead-looking input or raw timeout.
- Add unit coverage for silence detection, received audio, microphone-start recovery, and Gemini timeout retry behavior.
- Advance the local development baseline to 1.0.062/versionCode 1080, above all install codes still advertised for rollback.

## 1.0.060 development (2026-12-01)

- Keep Android's package installer screen out of the update flow. MA submits only the verified self-update session and never launches an APK-install intent or taps through system UI.
- When Android's per-source install permission is missing, open MA's specific Android permission settings once; when the user returns after allowing it, resume the staged update automatically.
- Request `USER_ACTION_NOT_REQUIRED` only when Android grants the declared silent self-update permission. The emulator release gate now fails if an installer UI appears and never approves it on the user's behalf.
- Advance the build baseline to 1.0.060/versionCode 1071.

## 1.0.059 development (2026-12-01)

- Manual latest-version check now downloads and applies an available update automatically without the in-app “update now?” dialog.
- Automatic updates request Android's silent self-update path and no longer open the Android installer, unknown-app-sources settings, or a fallback installer screen. If Android denies silent install, MA keeps the verified package and reports the blocked status in-app.
- Advance the release build baseline to 1.0.059/versionCode 1070, above active rollback install codes.

## 1.0.058 released (2026-12-01)

- Settings now save an automatically named, app-private `ma-3c44c3e1b8-settings.json` snapshot whenever MA settings are saved; no Android filename picker is shown.
- Added a direct restore action for that snapshot and kept importing a separately selected MA JSON backup. Imported values are committed to encrypted app settings, mirrored to the automatic snapshot, and reflected after the settings screen reopens.
- Restore the automatic snapshot on startup only when existing and legacy app settings are absent; keep Android cloud backup disabled for the credential-bearing local file.
- Show whether an API key/token is already saved without exposing it or making blank fields look like lost settings.
- Bump the release build baseline to 1.0.058/versionCode 1062, above the active rollback install codes.

## 1.0.057 development (2026-12-01)

- Persist the verified pending-update path and recovery metadata synchronously before handing the install to Android, so a process restart cannot lose the update that was just downloaded.
- Keep the 1.0.056 exact-version confirmation flow and automatic AutoSync behavior.
- Set the release build baseline to 1.0.057/versionCode 1055.

## 1.0.056 development (2026-12-01)

- Make “최신 버전 확인” show the exact MA version and ask 확인/취소 before downloading a regular update; 확인 immediately starts download and installation.
- Keep mandatory emergency updates automatic, and replace the confusing “Android 설치 화면에서 업데이트를 확인하세요” app status with a clear installation-started status.
- Remove the manual “지금 동기화” action from settings; AutoSync continues on its automatic schedule and after settings are saved.
- Advance the release build baseline to 1.0.056/versionCode 1054, above every active rollback install code.

## 1.0.055 development (2026-12-01)

- Add app-settings text backup and import for Gemini API key, NAVER Client ID/Secret, AutoSync repository/branch/write token, and AutoUpdate manifest URL.
- Imported credentials are written back to Android Keystore-encrypted app storage. The backup is app-ID scoped and rejects malformed or oversized files.
- Warn before export that the selected JSON file contains readable secrets; use Android's file picker to save or restore it without retyping keys.
- Bump the build baseline to 1.0.055/versionCode 1048, above the active rollback catalog.

## 1.0.054 released (2026-12-01)

- Fix the recurring “update file integrity” message when Android actually rejected a silent install: check the required permission, fall back to Android's confirmation flow, and report installer failures separately from SHA-256 failures.
- Close the PackageInstaller write stream before commit, verify install callbacks against PackageManager, and retain staged recovery packages until installation is confirmed.
- On a real APK digest mismatch, retry one cache-busted GitHub asset download; still reject persistent mismatches without staging the package.
- Publish MA 1.0.054/versionCode 1043 to the stable feed after the signed candidate passed the AVD updater regression and exact 1.0.050-to-1.0.054 signed upgrade. Stable feed commit: `b4b60f753313eb5f0f55efcf6d8a3bcad2068b53`.
- Refresh rollback catalog with installable signed packages for source versions 1.0.050, 1.0.049, 1.0.044, and 1.0.042.

## 1.0.050 released (2026-11-30)

- Verify an AutoUpdate install result against PackageManager before clearing its staged recovery package; stale or mismatched installer callbacks no longer erase a still-needed update.
- Recover verified pending updates after a bounded retry delay, avoid duplicate active installer sessions, and keep the staged package available across retryable failures.
- Distinguish APK signing-certificate mismatch from SHA-256 mismatch in the displayed recovery message.
- Verify the stable GitHub feed, current APK, and rollback catalog, then exercise the live feed and downloaded release APK in an AVD update from 1.0.040 (1027) to 1.0.050 (1039).

## AutoUpdate integrity-error root cause and retry (included in 1.0.054)

- The repeated legacy integrity message was not proof of a bad APK hash. Historical 1.0.042 source requests silent installation without checking for Android's required permission, and its generic `SecurityException` handler labels installer failures as file-integrity failures. The current path checks the permission and falls back to Android's normal confirmation flow; PackageInstaller errors are reported separately.
- Close the APK write stream before committing the PackageInstaller session. This fixes the separate installer rejection that was also previously surfaced through the same integrity-error message.
- When an APK download's SHA-256 differs from the release manifest, discard the bytes and perform one fresh download before failing; never stage a package unless the digest, package, version, and signing certificate all validate.
- Add a cache-busting nonce only to GitHub release asset URLs for the retry. Leave signed object-storage URLs untouched so their signatures remain valid.
- Add AVD coverage where the first APK response is corrupt and the second is valid, plus a persistent wrong-digest case that must still fail closed without staging an APK.

## AutoUpdate release workflow safeguard (2026-11-30)

- Stable-feed promotion now fails closed unless the exact signed candidate completes the disposable AVD AutoUpdate/install regression first; missing test tooling, timeout, or test failure leaves the stable feed unchanged.
- Verify this gate with release tests that require the AVD step to run before the stable-feed write and that convert an AVD failure into a blocked promotion.

## Stable-to-candidate release gate follow-up (included in 1.0.054)

- Before promotion, download the exact APK advertised by the current stable feed and verify its feed SHA-256, package, version name/code, and signing certificate. Missing, stale, or mismatched baseline data blocks promotion before the stable pointer changes.
- Test two distinct paths on the disposable AVD: the current-source updater simulation uses a same-signer debug baseline/candidate pair, while Android separately upgrades the exact archived stable release APK to the release-signed candidate. This prevents a debug/release signing mismatch from invalidating the updater simulation and prevents rebuilt historical source from standing in for an actual released APK.
- Launch both release-signed APKs on the AVD before promotion: confirm the currently advertised stable build starts, then confirm the upgraded candidate starts with its expected installed version. Immediate process crashes or missing launcher activity now block promotion and preserve the stable feed.
- Stage the exact signed APKs under the temporary ASCII test path before invoking Android SDK tools. This keeps release verification working when a project folder contains Korean or other non-ASCII characters.
- Do not label a device “latest” when the update feed's versionCode is behind the installed build, or when the code matches but the version name differs. Show a feed-behind or version-metadata mismatch state instead; the emulator now injects both cases and checks the displayed result.
- The 1.0.054 promotion gate confirmed the archived MA 1.0.050/versionCode 1039 and signed 1.0.054/versionCode 1043 candidate both launched on the AVD, the exact baseline upgraded to the candidate, and all 11 current-source AutoUpdate instrumentation cases plus launch-to-install passed before the stable feed was changed.

## 1.0.049 released (2026-11-30)

- Persist PackageInstaller attempt, session, and terminal-failure state so a killed or rejected update cannot remain stuck forever.
- Retry a stranded verified update after a 30-minute backoff, with three bounded automatic attempts; avoid duplicate active installer sessions and let an explicit user retry reset the budget.
- Keep verified staged packages intact across retryable errors and make Android permission/cancellation states visible rather than reopening dialogs repeatedly.
- Avoid a permanent retry stall if the device clock moves backward between installer attempts.
- Add emulator regression coverage for retry timing, active sessions, permission waits, terminal failures, and the retry cap.
- Retry a previously verified local package even without internet; defer only new feed checks until connectivity returns.
- Release inactive PackageInstaller sessions left behind by a process death before starting the bounded retry, preventing stale sessions from piling up or blocking later attempts.

# MA change history

## 1.0.047 development (2026-11-30)



- Add a read-only app-private provider that exposes only the verified staged update package to Android with a temporary URI read grant.
- Retry through Android’s installer intent when the direct PackageInstaller session fails; prevent repeated fallback loops and never expose arbitrary app files.
- Add an emulator regression covering the installer URI, provider restrictions, and staged package bytes.


## 1.0.046 development (2026-11-30)

- Request Android's `UPDATE_PACKAGES_WITHOUT_USER_ACTION` permission so eligible devices can install MA's verified self-update without a per-update confirmation screen.
- Keep the existing PackageInstaller fallback: Android may still show its own approval screen when device policy or install-source permission requires it.
- Align Gradle's default build version with root and packaged metadata at 1.0.046 / versionCode 1033.

## 1.0.045 development (2026-11-30)

- Close the staged APK input and PackageInstaller write stream before committing the install session. Android rejects commits while a write stream is open; MA had incorrectly shown this installer rejection as a SHA-256 integrity failure.
- Log PackageInstaller failures and show an installer-stage message instead of mislabeling install rejection as package-integrity failure.
- Update the disposable AutoUpdate AVD server to route cache-busted feed requests by URL path, keeping the full emulator regression valid with uncached manifest checks.

## 1.0.044 development (2026-11-30)

- Bypass shared CDN caching for every AutoUpdate manifest check so a newly promoted stable feed is visible immediately.
- Add no-cache request headers and per-check query nonces to stable, emergency, and rollback feed reads.
- Add regression coverage for cache-busting manifest URLs.

## 1.0.043 development (2026-11-30)

- Clear a staged update after Android has installed that version, even when the PackageInstaller callback could not bring MA back to the foreground.
- Prevent startup and manual update checks from reapplying an already-installed package.
- Add debug-only AutoUpdate failure diagnostics and regression coverage for stale pending-update state.

## 1.0.042 development (2026-11-30)

- Added an independent app-repository emergency update feed, checked before the ordinary AutoUpdate manifest so a broken stable feed does not block a published mandatory recovery package.
- Emergency packages still require the expected app/package identity, HTTPS release URL, SHA-256 match, strictly higher Android versionCode, and the installed app's signing certificate.
- Added an emulator regression proving the independent emergency feed stages the mandatory package even when the normal stable package has a bad SHA; the normal feed resumes after recovery staging.
- Kept up to 1,000 verified rollback sources selectable instead of truncating the catalog at 50.
- Added regression tests for recovery-feed validation, publication target, and rollback history retention.

## 1.0.041 development (2026-11-30)

- Retry transient Gemini HTTP 503 responses twice with exponential backoff and jitter, then show a service-busy message instead of a generic connection failure.
- Keep authentication, quota, and unsupported-model errors distinct; do not retry invalid-key or quota responses.
- Add transport-level tests for successful recovery, bounded retry exhaustion, and non-retryable authentication failures.

## 1.0.040 development (2026-11-29)

- Verify that NAVER Maps is installed and can handle the public-transit route URI before claiming the handoff succeeded.
- Target the NAVER Maps package explicitly, keep Kakao Taxi package visibility, and distinguish missing-app installation guidance from a failed route handoff.
- Tell the user the verified destination was sent to NAVER Maps and that the route screen needs review; do not claim the external route screen was verified from inside MA.

## 1.0.039 development — Gemini audio-first conversation (2026-11-29)

- Changed a normal held-microphone turn from separate audio transcription and text interpretation calls to one Gemini request that receives the WAV audio, active destination context, and recent dialogue, then returns both the heard phrase and structured intent/search conditions.
- Pending place confirmation is also classified from the captured audio in one request; explicit denial, correction, and cancellation continue through existing local safety guards before any map handoff.
- Kept the transcript only as internal conversation context and for deterministic flow guards; destination intent is now interpreted from the original audio in the same model turn.
- Adjusted the area-only recovery guard to trust a place type Gemini retained from the raw audio even when its returned transcript omitted that word; it still asks what to find when the structured interpretation contains only a neighborhood.
- Added request-payload and response-contract tests for audio-first destination interpretation and confirmation handling.

## Destination dialogue robustness (2026-11-29)

- Scoped rejected-place tracking to a logical destination task and its normalized active conditions, so a fresh request can select a place rejected in an older task while same-task retries keep rejected places out. Candidate identity now uses normalized place name, address, and category rather than fragile coordinate precision.
- Added a request-action field to Gemini destination interpretation to distinguish a new destination from a condition update, a same-task continuation, or unrelated conversation; older responses default safely to continuation.
- Kept medical-category context when a short clarification supplies only a neighborhood, while allowing an explicitly spoken different category or non-medical destination to replace it.
- When a user rejects the inherited neighborhood without naming a replacement, or asks for somewhere nearby without location support, removes the old area from both resolved conditions and NAVER query and asks for an area instead of silently reusing it.
- Prevented a spoken “아니라고” and similar clear rejection from being treated as a new destination request that repeats the old candidate.
- Counted one unclear answer once across local and Gemini confirmation classification; repeated unclear answers now reach the existing safe stop without starting navigation.
- Required Gemini to return both the active resolved destination conditions and a separate NAVER search query, and used the resolved conditions for filtering and follow-up state so replaced destinations do not inherit stale constraints.
- Preserved city-to-district-to-neighborhood refinements while replacing superseded siblings; ambiguous narrower-region exclusions now stop for a complete area clarification instead of searching an underspecified district.
- Prevented a short city prefix from stripping composite destinations such as “부산역” from NAVER queries or allowing an unrelated result elsewhere in Busan; rejected model-inferred regions and stale medical categories that the user did not say for an explicit non-medical destination.
- Added a human speech-recovery guard: if a new request is transcribed as only a neighborhood (for example, “서동”), MA asks what place the user meant instead of searching or routing to the neighborhood; short area replies still work when they answer an existing clarification.
- Added senior-user conversation scenarios covering a dropped clinic word, area-only follow-up, wrong-area NAVER candidates, a plain “아니”, a changed clinic-to-pharmacy request, and two unclear answers; none can hand off an unverified or rejected destination.
- Distinguished an exact station destination from a nearby-search anchor: “부산역으로 가자” still requires the station candidate, while “부산역 근처 카페” can accept a NAVER cafe result whose name is not the station, after matching the requested nearby place type. The raw latest utterance is now passed into both Gemini and CLOVA candidate filtering so the model's shortened query cannot erase nearby intent.
- Preserved explicit university-hospital names such as “부산대병원” when the model shortens the query to “병원”; candidate matching treats “대/대학교” as a spelling alias only at the beginning of the candidate name, so a different branch such as “양산부산대학교병원” cannot pass as “부산대병원”.
- Kept rejected places excluded across condition refinement within one logical task, while isolating them from a fresh task; added regression cases for city-token boundaries, refinement, replacement, and rejection lifetime.
- Blocked model acceptance when the latest utterance contains explicit denial or correction language, and invalidated older voice/search responses when a newer microphone turn begins.
- Added regression coverage for negative/correction utterances and malformed/incomplete AI destination interpretations.

## 1.0.038 development (2026-11-28)

- Added NAVER CLOVA Voice speech output with Android TTS fallback, using the already configured NAVER API credentials; temporarily backs off after service failures to avoid repeated long waits.
- Let a newly held microphone request supersede an in-flight destination search, and isolate assistant work so stale search responses cannot replace the newer request or block its recognition.
- Added an AVD UI regression for the approved home controls and the missing-key setup path; unconfigured local-feed updater instrumentation now skips cleanly while the disposable feed harness still runs the full updater scenario.
- Preserved the last eight user/assistant turns in memory for the current destination task, sent them to HyperCLOVA X during clarification and confirmation, and cleared them after handoff, rejection, timeout, or activity shutdown.
- Exposed a rollback action from the mandatory emergency-update screen so a staged emergency package does not hide the app's recovery path; a chosen signed rollback package replaces the pending mandatory package.
- Corrected the HCX-005 request token field to `maxTokens` and added regression coverage for clarification history, no-loop rejection, and rollback while an emergency package is pending.
- Disposable AVD verification caught and fixed the previously inaccessible rollback label and recovery path; the automatic update, rollback catalog, forced older-source package, SHA rejection, and Android installer boundary now pass together.

## 1.0.037 development (2026-11-28)

- Rebuilt the MA home screen around the approved senior-friendly layout: MA title, Mother’s Assistant subtitle, press-and-hold microphone, and a small taxi shortcut.
- Connected held audio capture to NAVER CLOVA Speech Recognition, HyperCLOVA X destination interpretation, NAVER API HUB local search, and spoken confirmation before opening a verified public-transit route in NAVER Maps.
- Kept explicit spoken area and place type in NAVER searches even if the AI proposes an over-short query, and added regression coverage for “부산 금정구 서동 피부과”.
- Rejected-place answers clear the pending candidate; unclear confirmation can only repeat once, and no navigation handoff occurs without affirmative confirmation.
- Stored NAVER and CLOVA credentials encrypted with Android Keystore and used the current NAVER CSR `/recog/v1/stt` endpoint.
- Built and launched the debug app in the MA A34 simulator; all 39 local JVM tests passed.

## Force-update release tooling (2026-11-28)

- Added `Release-Mobile.cmd force-update <source-version-name-or-code-or-commit>` to rebuild a selected historical MA source at the next higher Android versionCode and publish it as a mandatory AutoUpdate override.
- The selected source keeps its own version label (for example, 1.0.001) while the install versionCode advances beyond the current feed, so Android accepts it as an update.
- Added unit and disposable AVD coverage for a forced 1.0.001 source overriding an ordinary feed that advertises 1.0.036.
- The AVD confirms the forced package reaches Android's PackageInstaller boundary and is accepted over the older baseline with the selected source label and higher install versionCode.
- Fixed the MA AutoUpdate AVD test setup to save and restore the configured GitHub repository using the current settings API.

## 1.0.036 development baseline (2026-11-27)

- Recreated the app from the current Mobile Basic Tool template.
- Preserved MA app ID, Android package, installed-app signing identity, and monotonic versionCode.
- Kept the pinned AutoUpdate and AutoSync modules and provisioned MA's app-specific AutoSync host.
- This is the clean MA foundation; product-specific assistant features will be rebuilt on it.

# Mobile Basic Tool change log

## 1.0.8 (2026-11-26)

- Fixed the mobile creation launcher to invoke the shared Basic Tool project generator in DesktopBasicTool; the old path pointed to a script that does not exist in MobileBasicTool.
- Added a clear early error when the shared generator is missing.
- The shared generator now derives new Android app version defaults from the current Gradle template shape instead of an obsolete hard-coded expression.

## 1.0.7 (2026-11-26)

- Process a valid mandatory emergency package before parsing ordinary release fields, so a broken latest-release record cannot block its recovery patch.
- Raise the bounded update manifest size to 1 MiB so long rollback histories remain readable; emulator coverage now includes 580 selectable version records.

## 1.0.6 (2026-11-26)

- Show the publisher's emergency-update guidance in the required-update screen after the verified package is staged.
- Keep the requested user-facing names “롤백” and “긴급패치” while preserving automatic updates, every rollback version, and the stable-version marker.

## 1.0.5 (2026-11-26)

- Completed the generic AutoUpdate base workflow: startup and timed checks automatically hand verified updates to Android's installer, stable rollback sources appear in the app, and mandatory emergency patches block normal use until applied.
- Rollback commands now publish verified historical sources into the per-app rollback catalog. Stable promotions rebuild those sources with install versionCodes above the new release, keeping Android-compatible rollback options available.
- Candidate metadata now records its exact source commit and source version; release commands reserve versionCodes used by rollback and active emergency installs.
- Prevented repeated automatic reopening of Android's install-permission settings after a user returns without granting permission.
- Added a disposable AVD test for automatic launch update download, rollback/emergency feed parsing, SHA rejection, and Android's installer permission boundary.

## 1.0.4 (2026-11-26)

- Added automatic PackageInstaller application after a verified update is downloaded; foreground checks run at launch and every ten minutes, with Android-managed background checks at its supported interval.
- Added an app-visible rollback list backed by verified, higher-versionCode rebuilds. Each promotion refreshes registered rollback sources above the new stable version so Android can install them without a downgrade.
- Added mandatory emergency patches. A verified emergency APK is downloaded automatically and the app is gated until it is applied; Android's installer remains the final permission and confirmation authority.
- Added release commands to register rollback sources, mark a tested source stable, publish a verified candidate as an emergency patch, and clear an emergency patch. Promotions preserve the stable marker and clear a superseded emergency patch.
- Release metadata now binds each APK to its exact source commit and source version; normal and emergency releases cannot reuse a versionCode reserved for rollback installation.
- Synchronized the template and packaged version metadata at 1.0.4 / versionCode 5.

## 1.0.3 (2026-11-25)

- Generated Android apps now receive the app-specific H255 AutoSync HTTPS endpoint and public trust certificate automatically.
- The local-only `.autosync.local.properties` file is excluded from Git; the build creates a provisioning asset only in its temporary output, and Android encrypts the app token into Keystore on first use.
- Added the AutoSync host certificate as an explicit trust anchor; apps still validate the configured host identity.
- Server-mode builds now fail closed if the app ID, HTTPS endpoint, local token profile, or trust certificate is missing or mismatched. The isolated Windows build staging step explicitly copies the ignored profile without printing its contents.
- Bumped the template version to 1.0.3 / versionCode 4; newly named apps still reset to their own 1.0.0 / versionCode 1.

## 1.0.2 (2026-11-21)

- Made schema-guard migration atomic and retryable, and protected old records when legacy hard deletes are followed by ID reuse.
- Preserved additive fields recursively inside JSON objects, treated arrays as replaceable leaves, and retained explicit JSON null values without confusing them with the string `"null"`.
- Added Android SQLite regression coverage for migration rollback/retry, nested merge behavior, stable array restoration, and legacy ID reuse.
- Corrected template release-feed guidance and removed the duplicate AutoSync URL property; new app generation still starts at version 1.0.0 / versionCode 1.

## 1.0.1 (2026-11-20)

- Added a rollback candidate command that rebuilds an older Git source at the next Android versionCode, keeping the stable update feed unchanged until promotion.
- Reject candidate versionCodes equal to or below the stable feed before contacting GitHub.
- Bumped the template app version to 1.0.1 (versionCode 2); the app generator explicitly resets new programs to 1.0.0 (versionCode 1).
- Verified the signed release build, release metadata, APK package/version identity, candidate promotion flow, and rollback version selection with local tests.

## AutoUpdate recovery follow-up (included in 1.0.054)

- Verify an AutoUpdate install result against PackageManager before clearing its staged recovery package; stale or mismatched installer callbacks no longer erase a still-needed update.
- Request `USER_ACTION_NOT_REQUIRED` only when the running app declares Android's `UPDATE_PACKAGES_WITHOUT_USER_ACTION` permission; otherwise use Android's normal user-confirmed installer path. If Android rejects the session, fall back to the system installer instead of calling the APK corrupt.
- Stop describing generic Android `SecurityException` failures as SHA-256 corruption; reserve the integrity message for actual digest, package, version, or signing checks.
- Reproduced the legacy 1.0.042 behavior on the AVD: its downloaded 1.0.050 APK had the expected SHA-256, but the installed 1.0.042 binary still reported an integrity error. The 1.0.042 manifest lacks the update-without-user-action permission, so this source fix cannot be injected into that already-installed binary.
- Revalidated unit tests and the current-source AVD update flow. The AVD runner now labels its historical version metadata as a current-source test build, not as the archived 1.0.040 APK.
- Rechecked the live GitHub AutoUpdate feed read-only: MA 1.0.050/versionCode 1039 and all three rollback APKs match their SHA-256, signer, package, and version metadata.
## 1.0.101 — 업데이트 직후 MA 재실행 권한 복구

- LDPlayer Android 14 로그에서 PackageInstaller가 완료 콜백으로 MA 화면을 직접 열 때 `balAllowedByPiSender=false`로 차단되는 원인을 확인했다. 1.0.100은 설치는 적용했지만 MA를 다시 열지 못했다.
- 기존 재실행 경로를 복구해 PackageInstaller 완료를 MA의 실제 시작 화면으로 전달하고 기존 앱 작업(task)을 유지한다. Android 14 이상은 MA 첫 실행 때 ‘다른 앱 위에 표시’ 권한을 한 번 허용해야 한다. 이 권한은 MA가 화면 위에 창을 띄우는 용도가 아니라 Android가 PackageInstaller 완료 후 MA를 다시 열도록 허용하는 데 쓴다. LDPlayer의 현재 설치본에는 아직 허용되지 않았다.
- versionCode 1715는 활성 긴급 패치 설치 코드 1714보다 높다. 로컬 `testDebugUnitTest` 전체 153개 테스트가 통과했다. LDPlayer에서 권한 허용 후 다음 온라인 업데이트의 자동 재실행까지 확인해야 검증 완료다.

## 1.0.102 — LDPlayer 온라인 재실행 검증

- 1.0.100에서 1.0.101로 AutoUpdate 온라인 설치가 적용된 뒤, 1.0.100 설치기 콜백은 Android 14의 백그라운드 실행 제한으로 차단됐다. 새 설치본 1.0.101은 실행되며 다음 업데이트를 처리할 수 있다.
- LDPlayer Android 14에서 재실행 권한을 허용한 뒤 ‘최신 버전 확인’으로 1.0.102를 온라인 설치했다. PackageInstaller 로그에 `Background activity start ... allowed because SYSTEM_ALERT_WINDOW permission is granted`와 MA 설치 완료 콜백이 남았고, 설치 후 MA 화면이 다시 열렸다.
- 후속 1.0.103에서 LDPlayer Android 14 앱 시작 자동 확인을 검증했다. 첫 요청은 공개 raw 피드 전파 지연으로 이전 버전이 반환됐고, 재확인 후 1.0.103을 자동 설치하고 MA 화면으로 복귀했다.

## 1.0.103 — 앱 시작 자동 확인 및 재실행 검증 통과

- LDPlayer Android 14에서 기존 1.0.102 (versionCode 1716)를 종료한 뒤 MA를 시작했다. 앱 시작 자동 확인이 versionCode 1717을 받아 Android 설치에 넘겼다.
- 설치 완료 로그에 MA received PackageInstaller completion launch가 남았고, 설치 직후 앱 버전은 1.0.103 (versionCode 1717), 최상위 화면은 MainActivity였다. 5초 이내에 확인했다.
- 최초 피드 요청은 GitHub raw의 이전 캐시 응답(1.0.102)을 반환했지만, 재요청에서 1.0.103 피드가 전달되어 자동 업데이트가 완료됐다. 이 전파 지연은 재현 시 업데이트 실패로 오인되지 않도록 기록한다.

## 1.0.104 — API 키 상태 표시 정리

- Gemini API 키 발급 페이지로 이동하는 버튼과 설정 상단의 중복 상태 요약을 제거했다. 세 키 입력란 바로 아래에 각각 제미나이 API 키 입력완료, 네이버 API 키 입력완료, 네이버 PW 키 입력완료 상태를 표시한다.
- 저장 상태 문구와 키 입력란 간격을 줄였다. 저장된 API 값과 자동 설정 백업 동작은 변경하지 않는다.
- versionCode 1718은 현재 공개 업데이트 코드 1717보다 높다.

- LDPlayer Android 14에서 기존 1.0.103 (versionCode 1717) 실행 후 앱 시작 자동 업데이트로 1.0.104 (versionCode 1718)가 설치되고 MainActivity로 복귀했다. 5초 안에 확인했다.
- 설정 화면에서 세 상태가 각각 입력완료로 표시되고 Gemini 키 발급 버튼은 보이지 않는 것을 UI 계층에서 확인했다. 설정에 저장된 세 키 값은 그대로 유지됐다.
## 1.0.105 — 설정 화면 단순화

- API 설정 입력칸을 처음에는 숨기고 제미나이·네이버 API·네이버 PW 상태 버튼만 표시한다. 버튼을 누르면 해당 입력칸과 키보드가 열린다. 저장하면 설정과 자동 백업 파일에 반영된다.
- 긴 설정 안내를 제거하고 AutoSync 저장소, GitHub 토큰, AutoUpdate 주소와 설정 파일 복구 기능은 추가 설정 안에 접었다. 업데이트·롤백 상태는 바로 사용할 수 있다.
- LDPlayer에서 1.0.104에서 1.0.105로 자동 업데이트 후 설정 화면의 버튼/편집 흐름을 검증한다.

## 1.0.106 — 설정 입력 항목 전환 동작 수정

- Gemini·네이버 API·네이버 PW 입력 버튼을 전환할 때 이전 입력칸을 닫아 한 번에 한 항목만 편집한다.
- 변경 내용은 LDPlayer에서 1.0.105에서 1.0.106으로 자동 적용한 뒤 각 입력칸과 키보드 동작을 확인한다.

## 1.0.107 — 설정 화면에서 API 키만 먼저 표시

- 기본 설정 화면에는 제미나이 API 키, 네이버 API 키, 네이버 PW 키의 입력 완료 버튼만 보인다. 버튼을 누르면 해당 키만 편집하고, 나머지 관리 항목은 더보기 안에서 연다.
- 업데이트/롤백, 동기화 상태, 저장소 및 설정 백업 기능은 더보기 안에서 계속 사용할 수 있다.
- testDebugUnitTest와 assembleDebug 통과. 1.0.106에서 앱을 새로 열자 30초 안에 자동 업데이트로 1.0.107 (versionCode 1721)이 설치됐고, PackageInstaller 완료 뒤 MainActivity가 다시 전면에 열렸다.
- LDPlayer 설정 기본 화면에는 세 API 키 입력 완료 버튼과 더보기만 표시했다. 버튼 전환 때 암호 입력창 하나만 표시·포커스되고, 설정을 취소한 뒤 세 키의 등록 완료 상태가 유지됐다. 버전·업데이트·롤백·동기화 및 백업 기능은 더보기 안에서 유지된다.
- 공개 후보 및 필수 긴급 업데이트 피드에 1.0.107을 배포했고, 두 피드 모두 versionCode 1721과 APK SHA-256을 확인했다.
