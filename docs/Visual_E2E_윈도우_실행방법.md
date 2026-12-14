# Visual E2E 실행 방법 · Windows 단계별 안내 (dev-7)

이 문서는 **Windows PC에서 Visual E2E 테스트를 처음부터 끝까지 실행하는 순서**를 설명합니다.
명령은 모두 **PowerShell** 기준입니다. 옵션 전체와 결과 해석은 [Visual_E2E_실행가이드.md](Visual_E2E_실행가이드.md),
시나리오 42개의 내용은 [Visual_E2E_시나리오_설명.md](Visual_E2E_시나리오_설명.md)를 보세요.

---

## 한눈에 보기

| 순서 | 할 일 | 언제 |
|---|---|---|
| 1 | 프로그램 설치 확인 (Docker Desktop, JDK 21, Maven, Node, Chrome) | 처음 한 번 |
| 2 | 프로젝트 준비 (패키지 설치, 비밀값 파일 만들기, 백엔드 라이브러리 받기) | 처음 한 번 |
| 3 | 테스트 환경 켜기 `npm.cmd run e2e:up` | 테스트할 때마다 |
| 4 | 테스트 실행 `node run.mjs --scenario=ALL --slow=600` | 테스트할 때마다 |
| 5 | 결과 보기 (`e2e\results\…\summary.md`, MySQL Workbench) | 테스트 후 |
| 6 | 테스트 환경 끄기 `npm.cmd run e2e:down` | 다 끝나면 |

> **왜 `npm`이 아니라 `npm.cmd`인가요?**
> PowerShell에서 `npm`을 그냥 쓰면 ① "스크립트를 실행할 수 없습니다(실행 정책)" 오류가 나거나 ② `--` 뒤의 옵션이 사라지는 경우가 있습니다.
> `npm.cmd`로 쓰면 둘 다 피할 수 있습니다. 테스트 실행은 `--`가 필요 없는 `node run.mjs …`로 바로 실행합니다.

---

## 1단계. 프로그램 설치 확인 (처음 한 번)

| 프로그램 | 버전 | 비고 |
|---|---|---|
| Docker Desktop | 최신 | 설치할 때 **WSL 2** 사용을 켭니다. 테스트 전용 MySQL·모의 PG가 여기서 돕니다. |
| JDK | **21** | 백엔드(Spring Boot) 실행용. `JAVA_HOME`이 JDK 21을 가리켜야 합니다. |
| Maven | 3.9 이상 | 백엔드를 `mvn spring-boot:run`으로 띄웁니다. `mvn`이 PATH에 있어야 합니다. |
| Node.js | 22 이상 (24 권장) | 테스트 러너·프론트엔드 실행용 |
| Google Chrome | 최신 | 테스트가 설치된 Chrome 창을 직접 띄웁니다. |

PowerShell을 열고 하나씩 확인합니다. 버전이 나오면 정상입니다.

```powershell
docker --version
```

```powershell
java -version
```

```powershell
mvn -v
```

```powershell
node -v
```

- `java -version`이 21이 아니면 JDK 21을 설치하고, **시스템 환경 변수**에서 `JAVA_HOME`을 JDK 21 폴더로 바꾼 뒤 PowerShell을 새로 엽니다.
- `mvn`을 못 찾으면 Maven 압축을 풀고, 그 안의 `bin` 폴더를 PATH에 추가한 뒤 PowerShell을 새로 엽니다.
- Chrome이 없으면 4단계에서 `--browser=chromium`을 붙이고, 먼저 `npx.cmd playwright install chromium`을 한 번 실행합니다.

---

## 2단계. 프로젝트 준비 (처음 한 번)

아래 예시는 프로젝트가 `C:\Projects\moimyeon-dev-7`에 있다고 가정합니다. **본인 경로로 바꿔서** 쓰세요.
폴더 이름에 한글·띄어쓰기가 있어도 됩니다(경로 전체를 큰따옴표로 감싸면 됩니다).

### 2-1. 프론트엔드 패키지를 Windows용으로 맞추기

`frontend\node_modules`는 운영체제마다 다릅니다. 맥에서 설치한 폴더는 Windows에서 화면 서버가 켜지지 않습니다.
(오류 예: `Cannot find module '@rollup/rollup-win32-x64-msvc'`)

**전달용 압축 파일(`moimyeon-dev-7_전달용.zip`)을 받은 경우: 할 일 없음**

압축 안의 `frontend\node_modules`가 이미 Windows용입니다. 압축만 풀고 2-2단계로 넘어가세요.
(압축은 탐색기에서 "모두 압축 풀기"로 풉니다. 비밀값 파일 `.env`, `e2e\.env.e2e`는 들어 있지 않습니다.
개발용 실행에 루트 `.env`가 필요하면 기존에 쓰던 파일을 복사해 넣거나 `.env.example`을 참고해 만드세요.)

**경우 A. 맥에서 폴더째 복사해 받은 경우** (`frontend\node_modules.win` 폴더가 있음)

원래 Windows에서 쓰던 폴더로 되돌립니다. 맥용 폴더를 지우고, `node_modules.win`의 이름을 `node_modules`로 바꿉니다.

```powershell
cd "C:\Projects\moimyeon-dev-7\frontend"
```

```powershell
Remove-Item -Recurse -Force node_modules
```

```powershell
Rename-Item node_modules.win node_modules
```

**경우 B. git으로 받았거나 `node_modules.win`이 없는 경우**

`node_modules`가 있으면 지우고 새로 설치합니다. 없으면 바로 `npm.cmd ci`만 실행합니다.

```powershell
cd "C:\Projects\moimyeon-dev-7\frontend"
```

```powershell
Remove-Item -Recurse -Force node_modules -ErrorAction SilentlyContinue
```

```powershell
npm.cmd ci
```

### 2-2. 테스트 러너 패키지 설치

```powershell
cd "C:\Projects\moimyeon-dev-7\e2e"
```

```powershell
npm.cmd ci
```

### 2-3. 테스트 전용 비밀값 파일 만들기

```powershell
npm.cmd run e2e:init
```

- `e2e\.env.e2e` 파일이 생깁니다. 테스트 DB 비밀번호, 모의 PG 토큰, 제어 API 토큰이 무작위로 들어 있습니다.
- 이미 파일이 있으면 기존 값을 그대로 둡니다(테스트 DB 비밀번호가 바뀌지 않게).
- 이 파일은 **git에 올리지 않습니다**(`.gitignore`에 등록되어 있음). 다른 사람에게 보내지 마세요.

### 2-4. 백엔드 라이브러리 미리 받기

처음 실행하면 Maven이 라이브러리를 내려받느라 몇 분 걸립니다. 3단계는 백엔드를 최대 4분까지만 기다리므로, 미리 한 번 받아 둡니다.

```powershell
cd "C:\Projects\moimyeon-dev-7\backend"
```

```powershell
mvn -q -DskipTests compile
```

오류 없이 끝나면 준비가 끝났습니다.

---

## 3단계. 테스트 환경 켜기 (테스트할 때마다)

1. **Docker Desktop을 실행**하고, 왼쪽 아래가 "Engine running"이 될 때까지 기다립니다.
2. PowerShell에서 실행합니다.

```powershell
cd "C:\Projects\moimyeon-dev-7\e2e"
```

```powershell
npm.cmd run e2e:up
```

이 명령이 순서대로 하는 일:

1. 테스트 전용 MySQL(3308)과 모의 PG(19091) 컨테이너를 켭니다.
   처음에는 MySQL을 새로 만들면서 `db\` 폴더의 SQL(01, 02, 04, 05, 06)을 자동으로 적용합니다.
2. 백엔드를 18080 포트로 켭니다(`visual-e2e` 프로필).
3. 프론트엔드를 15173 포트로 켭니다.
4. 둘 다 응답할 때까지 기다립니다.

마지막에 아래와 비슷하게 나오면 성공입니다.

```text
준비 완료
  화면    http://127.0.0.1:15173
  백엔드  http://127.0.0.1:18080 (스키마 moimyeon_e2e, 가상 시각 …)
  MySQL   127.0.0.1:3308 / moimyeon_e2e (Workbench로 조회 가능)
  모의 PG 127.0.0.1:19091 · 장부 e2e/.data/mock-pg/payments.json
```

상태만 확인하고 싶을 때:

```powershell
npm.cmd run e2e:status
```

> 개발용 환경(MySQL 3307, 백엔드 8080, 프론트 5173)과 포트가 다르기 때문에 **개발용 환경이 켜져 있어도 같이 켤 수 있습니다.** 개발용 DB(`moimyeon`)와 결제 장부는 건드리지 않습니다.

---

## 4단계. 테스트 실행

**반드시 `e2e` 폴더에서, 한 번에 하나만 실행하세요.** 두 개를 동시에 돌리면 서버 시계와 결제 대기열을 같이 써서 서로 실패하게 만듭니다.

### 전체 42개를 눈으로 보면서 실행 (추천)

```powershell
node run.mjs --scenario=ALL --slow=600
```

- 역할마다 Chrome 창이 따로 뜹니다(강사 창, 수강생1 창 …).
- 창 오른쪽 위의 **HUD**에 현재 시나리오, 단계, 서버 가상 시각, 최근 확인 결과(✔/✘)가 보입니다.
- `--slow=600`은 클릭·입력마다 0.6초씩 쉬어 동작을 눈으로 따라가기 쉽게 합니다. 숫자가 작을수록 빠릅니다.
- 처음부터 끝까지 약 25~30분 걸립니다.

### 시나리오 하나를 한 단계씩 멈추면서 보기

```powershell
node run.mjs --scenario=P03 --step --slow=600
```

- 단계마다 멈춥니다. **Enter**(또는 HUD의 "다음 ▷")를 누르면 다음 단계로 넘어갑니다.
- 멈춰 있는 동안 MySQL Workbench로 DB를 조회해 볼 수 있습니다(5단계 참고).
- 한 단계에서 **30분 넘게** 멈춰 두면 로그인 세션이 끝나서 다음 단계가 401로 실패합니다. 다시 실행하면 됩니다.

### 창 없이 빠르게 전체 확인

```powershell
node run.mjs --scenario=ALL --slow=0 --headless --no-pause-on-fail
```

- 화면을 띄우지 않아 약 10분이면 끝납니다. 통과 여부만 빠르게 볼 때 씁니다.

### 그 밖의 예

| 목적 | 명령 |
|---|---|
| 여러 개만 | `node run.mjs --scenario=A08,C05,W03 --slow=600` |
| 묶음 단위 | `node run.mjs --scenario=PG --slow=600` (`AUTH`, `COURSE`, `PG`, `WORKFLOW`, `W`, `F`) |
| 시나리오 목록만 보기 | `node run.mjs --list` |
| Chrome 대신 Chromium | `node run.mjs --scenario=ALL --browser=chromium` |

### 실행 중 키보드 (PowerShell 창에서)

| 키 | 동작 |
|---|---|
| `p` 또는 스페이스 | 일시정지 / 재개 |
| Enter 또는 `n` | 다음 단계 (단계 모드에서) |
| `s` | 단계 모드 켜기/끄기 |
| `q` | 지금 시나리오가 끝나면 종료 |
| Ctrl+C | 즉시 종료 |

- 실패하면 기본적으로 그 자리에서 멈추고 창을 남겨 둡니다. 화면을 확인한 뒤 Enter로 계속합니다. 멈추지 않게 하려면 `--no-pause-on-fail`을 붙입니다.
- 전체가 끝나면 창을 열어 둔 채 기다립니다. PowerShell 창에서 Enter를 누르면 닫힙니다.

---

## 5단계. 결과 보기

### 결과 파일

실행이 끝나면 PowerShell 마지막 줄에 결과가 나옵니다.

```text
결과 42/42 통과 · e2e/results/261209094348d327/summary.md
```

- `e2e\results\<실행ID>\summary.md`: 시나리오마다 PASS/FAIL, 확인 건수, 실패 이유(기대값/실제값)를 표로 정리합니다.
- 실패한 시나리오는 `e2e\results\<실행ID>\<시나리오ID>\` 폴더에 스크린샷, API 요청·응답, DB 행, 모의 PG 장부를 남깁니다.

### PASS 기준

시나리오마다 **브라우저 화면(UI) · 백엔드 응답(API) · MySQL 저장값(DB)** 세 가지를 모두 확인하고, 셋 다 기대와 같아야 PASS입니다.

### MySQL Workbench로 테스트 DB 보기

새 연결을 하나 만듭니다.

| 항목 | 값 |
|---|---|
| Hostname | `127.0.0.1` |
| Port | `3308` |
| Username | `moimyeon_e2e` |
| Password | `e2e\.env.e2e` 파일의 `E2E_DB_PASSWORD` 값 |
| Default Schema | `moimyeon_e2e` |

- 연결 후 쿼리 창 위에서 `moimyeon_e2e`가 선택되어 있는지 확인합니다.
- 쿼리는 실행할 문장에 커서를 두고 **Ctrl+Enter**(그 문장만), 또는 **Ctrl+Shift+Enter**(전체)로 실행합니다.
- 같은 시나리오를 여러 번 돌리면 데이터가 쌓입니다. 최신 실행은 `users.id`가 가장 큰 계정으로 찾습니다(테스트 시계가 고정이라 `created_at`은 실행마다 같습니다).

Workbench 없이 PowerShell에서 바로 보기:

```powershell
node scripts\sql.mjs
```

| 명령 | 보여 주는 것 |
|---|---|
| `node scripts\sql.mjs` | 최근 클래스 30개 |
| `node scripts\sql.mjs --course=12` | 클래스 12의 모집·후보·신청·결제·제안 |
| `node scripts\sql.mjs --email=p03-s1-<실행ID>@e2e.test` | 계정 하나와 그 계정의 결제 요청 (이메일 전체를 정확히) |
| `node scripts\sql.mjs --checkouts` | 최근 PG 결제 요청과 모의 PG 장부의 시도 횟수 |
| `node scripts\sql.mjs --print` | Workbench에 붙여 넣을 SQL 예시만 출력 |

---

## 6단계. 테스트 환경 끄기

```powershell
cd "C:\Projects\moimyeon-dev-7\e2e"
```

```powershell
npm.cmd run e2e:down
```

- 백엔드·프론트엔드를 끄고, 테스트 전용 컨테이너를 멈춥니다.
- **테스트 데이터(DB, 모의 PG 장부)는 그대로 남습니다.** 다음에 켜면 이어서 볼 수 있습니다.

### 데이터까지 비우고 싶을 때 (원할 때만)

```powershell
npm.cmd run e2e:reset
```

- 테스트 환경이 **켜져 있는 상태**에서 실행합니다.
- `moimyeon_e2e`의 모든 행과 테스트용 모의 PG 장부를 지웁니다. 테이블 구조는 남습니다.
- 스키마 이름이 `_e2e`로 끝나지 않으면 거부하므로, 개발용 `moimyeon` DB는 지워지지 않습니다.
- 되돌릴 수 없습니다. 다만 테스트는 필요한 계정·클래스를 매번 새로 만들기 때문에 다시 실행하면 데이터가 다시 쌓입니다.
- 실행 결과 폴더(`e2e\results\`)는 따로 지워야 합니다. 탐색기에서 안의 폴더를 휴지통으로 옮기면 됩니다(`results` 폴더 자체는 남겨 두세요).

---

## 7. Windows에서 자주 겪는 문제

| 증상 | 원인과 해결 |
|---|---|
| `npm : 이 시스템에서 스크립트를 실행할 수 없으므로…` | PowerShell 실행 정책 때문입니다. `npm` 대신 **`npm.cmd`** 를 쓰세요. |
| `npm run e2e:visual -- --scenario=P03`가 옵션을 무시함 | PowerShell이 `--`를 지운 경우입니다. **`node run.mjs --scenario=P03`** 으로 실행하세요. |
| `오류: Docker가 실행 중이 아닙니다` | Docker Desktop을 켜고 "Engine running"이 될 때까지 기다린 뒤 다시 `npm.cmd run e2e:up` |
| `백엔드 제어 API가 240초 안에 준비되지 않았습니다` | 첫 실행이라 Maven이 라이브러리를 받는 중이거나 백엔드가 실패한 경우입니다. `e2e\.data\logs\backend.log`를 확인하세요. `npm.cmd run e2e:down` → 2-4단계 `mvn -q -DskipTests compile` → `npm.cmd run e2e:up` 순서로 다시 합니다. |
| `backend.log`에 `release version 21 not supported` | Maven이 JDK 21이 아닌 Java를 쓰고 있습니다. `mvn -v`의 Java 버전을 확인하고 `JAVA_HOME`을 JDK 21로 바꾸세요. |
| `프론트엔드가 60초 안에 준비되지 않았습니다` + `frontend.log`에 `@rollup/rollup-win32-…` | `frontend\node_modules`가 맥용입니다. 2-1단계를 하세요. |
| `포트 3308 … already allocated` | 다른 프로그램이 3308을 쓰는 중입니다. 그 프로그램을 끄거나 `e2e\.env.e2e`의 `E2E_DB_PORT`를 바꾼 뒤 `npm.cmd run e2e:up`. |
| `ECONNREFUSED 127.0.0.1:18080` | 테스트 환경이 꺼져 있습니다(PC 재시작, 절전, Docker 재시작 등). `npm.cmd run e2e:status`로 확인하고 `npm.cmd run e2e:up` |
| Chrome 창이 안 뜨고 `chrome` 관련 오류 | Chrome이 설치되어 있지 않습니다. 설치하거나, `npx.cmd playwright install chromium` 후 `--browser=chromium`을 붙이세요. |
| 갑자기 실패가 많아짐 | 테스트를 두 개 동시에 돌렸는지 확인하세요. 하나가 끝난 뒤 실패한 시나리오만 다시 돌리면 됩니다. |
| 단계 모드에서 오래 멈춘 뒤 401 | 로그인 세션(30분)이 끝난 것입니다. 그 시나리오를 다시 실행하세요. |

---

## 참고: 무엇이 따로 분리되어 있나

| 구분 | 개발용 | 테스트 전용 |
|---|---|---|
| Docker 프로젝트 | `moimyeon-mvp` | `moimyeon-e2e-7` |
| MySQL | 3307 / `moimyeon` | 127.0.0.1:3308 / `moimyeon_e2e` |
| 모의 PG | 9091 | 127.0.0.1:19091, 장부 `e2e\.data\mock-pg\payments.json` |
| 백엔드 / 프론트 | 8080 / 5173 | 127.0.0.1:18080 / 127.0.0.1:15173 |
| 비밀값 | 루트 `.env` | `e2e\.env.e2e` |
