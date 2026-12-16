# 모이면 강사 섭외 MVP (P0) 범위

개정 2026-12-16 (8b단계). 요구서의 P0 항목을 구현한 상태입니다. P1(알림, 확정 후 취소, 강의료 범위 필터, 결제)은 하지 않았습니다.
각 항목의 이유는 괄호 안 결정 번호의 [결정 기록](docs/decisions/000-결정-목록.md)에 있습니다.

## 누가 무엇을 하나

계정은 하나입니다. 가입하면 누구나 섭외자로 강사를 찾고 요청할 수 있고, 강사 프로필을 저장하면 강사 역할(`HOST`)이 더해집니다. 한 계정이 강사이면서 다른 강사를 섭외할 수도 있습니다. 자기 자신에게는 요청할 수 없습니다.

### 강사
- **프로필**: 직업·활동, 대표 강의, 소개, 약력, 출강 사례(선택), 강의 분야(13개 중 복수)와 분야별 세부 분야(모두 8개까지), 활동 지역, 출강 지역(시/도 전체 또는 시/군/구, 최대 30개), 강의료(시간당·회당·협의), 연락처(기본값은 계정 전화·이메일) (결정 011, 017, 021)
- **요일별 가능 시간**: 요일마다 여러 구간. 같은 요일 안에서 겹치면 거절, 맞닿는 것은 허용 (결정 003, 004, 012)
- **외부 일정**: 외부 강의·개인 일정을 날짜·시각으로 등록·삭제. 여러 날에 걸쳐도 됨. 확정 강의와 겹치면 등록 안 됨 (결정 012)
- **내 일정 달력**: 월 달력에 날짜별 상태(확정 강의·외부 일정·가능 시간), 날짜를 누르면 그날 상세 (결정 017)
- **받은 요청함**: 응답 필요 / 확정 / 지난 요청 탭. 요청 상세에서 희망 일정으로 수락, 또는 사유(일정·주제·조건·기타)를 골라 거절. 지금 수락할 수 없는 희망 일정은 "지금은 불가"로 표시 (결정 007, 015)

### 섭외자
- **강사 찾기**: 키워드(강사명·대표 강의·소개·약력·직업·세부 분야)·분야·세부 분야·직업·시/도·시/군/구·날짜·시간대로 찾기. 세부 분야와 직업은 체크박스(여러 개 중 하나). 조건은 주소에 남아 뒤로 가기·공유가 됨. 20명씩 더 보기 (결정 013, 018, 021)
- **강사 상세**: 검색 화면 위 대화상자(주소 `#/instructors/{id}`). 공개 프로필(연락처 없음)과 90일 가능 달력. 고를 수 없는 날(쉬는 날·마감 지남·종일 막힘)은 누를 수 없고, 그날 가능한 구간 안에서 30분 단위로 시작·종료를 고름 (결정 009, 018)
- **섭외 요청**: 기관명·담당자·주제·대상·인원·강의 장소·예산과 희망 일정 1개. 최소 3일 뒤부터 요청 가능 (결정 014, 021)
- **보낸 요청**: 상태별 목록과 상세. 확정되면 확정 강의와 강사 연락처가 보임. 거절·만료·자동 마감이면 이유와 "같은 조건으로 다른 강사 찾기" 링크. 응답 대기 중에는 취소 가능

## 규칙 (P0)

| 규칙 | 값·내용 | 결정 |
|---|---|---|
| 응답 기한 | 요청 후 48시간과 가장 이른 희망 일정 시작 중 빠른 쪽 | 005 |
| 희망 일정 수 | 1개 (설정값 `max-preferred-slots=1`. 서버는 N개를 처리할 수 있음) | 005, 014, 021 |
| 이동 여유 | 확정 강의와 외부 강의 앞뒤 30분은 요청·수락 불가 (개인 일정에는 적용 안 함). 맞닿는 시각은 겹침 아님 | 004 |
| 요청 가능 날짜 | 오늘부터 3일 뒤 ~ 90일 | 012, 014 |
| 요청은 시간을 잡지 않음 | 요청만으로는 강사 달력이 막히지 않음. 수락해야 확정 | 005 |
| 수락 시 자동 마감 | 수락한 시간(±30분)과 겹치는 다른 대기 요청의 희망 일정을 닫고, 남은 희망 일정이 없으면 요청을 "자동 마감" | 007 |
| 동시 수락 | 강사 행을 잠근 뒤 겹침을 다시 확인하고 확정 (같은 강사 이중 확정 0) | 006 |
| 같은 강사에게 대기 요청 | 섭외자 한 명당 강사 한 명에게 대기 요청 1건 | 005 |
| 연락처 공개 | 강사 연락처는 확정된 요청의 그 섭외자에게만. 섭외자가 요청서에 적은 담당자 연락처는 강사가 요청 즉시 봄 | 009 |
| 만료·완료 | 30초마다 기한 지난 대기 요청을 만료, 끝난 지 1시간 지난 확정 강의를 완료 | 016 |
| 시간대 | 모든 시각은 한국 시각(Asia/Seoul) | 003 |

값은 `backend/src/main/resources/application.properties`의 `moimyeon.booking.*`, 분야·시/도 목록은 `moimyeon.catalog.*`에 있습니다.

## 상태 (결정 010)

| 대상 | 처음 | 바뀔 수 있는 상태 |
|---|---|---|
| 섭외 요청 | 응답 대기 `PENDING` | 확정 `ACCEPTED`, 거절 `DECLINED`, 만료 `EXPIRED`, 자동 마감 `CLOSED_BY_CONFLICT`, 섭외자 취소 `CANCELLED_BY_CLIENT` |
| 희망 일정 | `OPEN` | 선택됨 `SELECTED`, 요청 종료 `RELEASED`, 겹쳐서 닫힘 `CLOSED_BY_CONFLICT` |
| 확정 강의 | `CONFIRMED` | 완료 `COMPLETED` (취소 `CANCELLED`는 P1) |

모든 상태 변화는 `booking_status_history`에 누가(섭외자·강사·시스템)·언제·왜를 남깁니다.

## 화면 (주소는 `#` 뒤)

| 주소 | 화면 |
|---|---|
| `/` | 강사 찾기 |
| `/instructors/{id}` | 강사 상세·달력·요청서 |
| `/requests`, `/requests/{id}` | 보낸 요청 목록·상세 |
| `/host`, `/host/requests`, `/host/profile` | 강사 공간: 내 일정, 받은 요청, 강사 프로필 |
| `/login`, `/profile` | 로그인·가입, 내 정보 |

## API (`/api`, 세션 + CSRF)

| 누가 | 메서드·경로 |
|---|---|
| 누구나 | `GET /instructors`(찾기: `q`, `field`, `jobs`, `tags`, `sido`, `sigungu`, `date`, `start`, `end`, `after`), `GET /instructors/options`(분야·시/도 목록), `GET /instructors/facets`(직업·세부 분야 필터 목록), `GET /instructors/{id}`, `GET /instructors/{id}/calendar` |
| 강사 | `GET·PUT /me/instructor-profile`, `GET·PUT /me/availability`, `POST /me/schedule-blocks`, `DELETE /me/schedule-blocks/{id}`, `GET /me/schedule` |
| 강사 | `GET /me/received-requests`, `GET /me/received-requests/{id}`, `POST …/{id}/accept`, `POST …/{id}/decline` |
| 섭외자 | `POST /booking-requests`, `GET /me/booking-requests`, `GET /me/booking-requests/{id}`, `POST …/{id}/cancel` |
| 계정 | `GET /auth/csrf`, `POST /auth/signup`, `POST /auth/login`, `POST /auth/logout`, `GET /me` |

자세한 형식은 백엔드를 켠 뒤 `/swagger-ui.html`에서 봅니다. 요청할 수 없는 시간이면 409와 함께 희망 일정별 이유(`conflicts`)를 돌려줍니다(무엇과 겹쳤는지는 숨김, 결정 009).

## 데이터 (`db/schema.sql`)

`users`, `instructor_profiles`, `instructor_fields`, `instructor_specialties`, `instructor_regions`, `availability_rules`, `schedule_blocks`, `booking_requests`, `booking_request_slots`, `bookings`, `booking_status_history` 11개뿐입니다. 이전 모집형 표(`courses`, `ranked_*` 등)와 모의 결제는 결정 022에서 뺐고, 옛 SQL은 `docs/보관/db`에 있습니다.
