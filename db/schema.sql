-- 모이면 · 강사 섭외 | MySQL 8.4 / InnoDB / utf8mb4_0900_ai_ci / Asia/Seoul
-- 새 DB에서 한 번 실행하는 전체 스키마입니다. 표 11개, 모두 이 서비스가 씁니다.
-- 결정 022: 예전 모집형 서비스 표와 안 쓰는 열을 빼고 01~08 마이그레이션을 이 파일 하나로 합쳤습니다.
--           옛 파일은 지웠고 git 기록(커밋 cc0f059 이전)에 남아 있습니다. 결정 기록: docs/decisions/
SET NAMES utf8mb4;
SET time_zone = '+09:00';

-- 계정. 가입하면 USER(섭외자), 강사 프로필을 저장하면 HOST(강사 역할이 더해짐, 결정 011 D12).
-- ADMIN 은 가입으로는 만들 수 없고, 강사 프로필을 저장할 수 없다(서버가 403).
CREATE TABLE users (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 email VARCHAR(255) NOT NULL UNIQUE,
 password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt',
 name VARCHAR(50) NOT NULL,
 phone VARCHAR(20),
 role VARCHAR(20) NOT NULL DEFAULT 'USER' CHECK (role IN ('USER','HOST','ADMIN')),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 강사 프로필 (users 1:1, 결정 011 D12)
CREATE TABLE instructor_profiles (
 user_id BIGINT NOT NULL PRIMARY KEY,
 intro VARCHAR(1000) NOT NULL,
 main_topics VARCHAR(300) NOT NULL COMMENT '대표 강의 주제',
 career_summary VARCHAR(1000) NOT NULL COMMENT '약력',
 job_title VARCHAR(30) COMMENT '직업·활동. 화면·API는 필수로 받음 (결정 021 G)',
 lecture_history VARCHAR(500) COMMENT '출강 사례 (선택, 결정 021 G)',
 base_sido VARCHAR(20) NOT NULL COMMENT '활동 지역 시/도',
 base_sigungu VARCHAR(30),
 fee_type VARCHAR(20) NOT NULL CHECK (fee_type IN ('HOURLY','PER_LECTURE','NEGOTIABLE')),
 fee_amount INT,
 contact_phone VARCHAR(20) NOT NULL COMMENT '확정된 섭외자에게만 공개 (결정 009)',
 contact_email VARCHAR(255) NOT NULL COMMENT '확정된 섭외자에게만 공개 (결정 009)',
 CONSTRAINT ck_fee CHECK ((fee_type = 'NEGOTIABLE' AND fee_amount IS NULL)
                       OR (fee_type <> 'NEGOTIABLE' AND fee_amount IS NOT NULL AND fee_amount >= 0)),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 INDEX idx_job_title (job_title, user_id),
 FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 강의 분야 (복수, 결정 011 D15)
CREATE TABLE instructor_fields (
 user_id BIGINT NOT NULL,
 field_code VARCHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 PRIMARY KEY (user_id, field_code),
 INDEX idx_field (field_code, user_id),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 세부 분야 (결정 021 H). 강사가 고른 분야마다 자유 입력 태그, 강사당 8개까지(서비스에서 검사)
CREATE TABLE instructor_specialties (
 user_id BIGINT NOT NULL,
 field_code VARCHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 tag VARCHAR(20) NOT NULL,
 PRIMARY KEY (user_id, field_code, tag),
 INDEX idx_specialty_tag (tag, user_id),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 출강 가능 지역 (복수). sigungu='*' 는 시/도 전체
CREATE TABLE instructor_regions (
 user_id BIGINT NOT NULL,
 sido VARCHAR(20) NOT NULL,
 sigungu VARCHAR(30) NOT NULL DEFAULT '*',
 PRIMARY KEY (user_id, sido, sigungu),
 INDEX idx_region (sido, sigungu, user_id),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 요일별 반복 가능 시간 (결정 003 D1). 1=월 ... 7=일. 자정을 넘는 구간은 허용하지 않음
CREATE TABLE availability_rules (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 weekday TINYINT NOT NULL CHECK (weekday BETWEEN 1 AND 7),
 start_time TIME NOT NULL,
 end_time TIME NOT NULL,
 CONSTRAINT ck_rule_range CHECK (end_time > start_time),
 INDEX idx_rule (user_id, weekday, start_time),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 외부 일정·개인 일정 = 불가 예외 (결정 003). 이동 여유는 EXTERNAL_LECTURE 에만 적용 (결정 004)
CREATE TABLE schedule_blocks (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL CHECK (kind IN ('EXTERNAL_LECTURE','PERSONAL')),
 starts_at DATETIME(6) NOT NULL,
 ends_at DATETIME(6) NOT NULL,
 memo VARCHAR(200),
 CONSTRAINT ck_block_range CHECK (ends_at > starts_at),
 INDEX idx_block (user_id, starts_at),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 섭외 요청 (결정 005, 010)
CREATE TABLE booking_requests (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 client_id BIGINT NOT NULL,
 instructor_id BIGINT NOT NULL,
 org_name VARCHAR(100) NOT NULL,
 contact_name VARCHAR(50) NOT NULL,
 contact_phone VARCHAR(20) NOT NULL COMMENT '강사에게 요청 즉시 공개 (결정 009 D16)',
 topic VARCHAR(200) NOT NULL,
 request_note VARCHAR(2000),
 audience VARCHAR(100) NOT NULL,
 expected_headcount INT NOT NULL CHECK (expected_headcount > 0),
 sido VARCHAR(20) NOT NULL,
 sigungu VARCHAR(30) NOT NULL,
 address_detail VARCHAR(255) NOT NULL,
 budget INT CHECK (budget IS NULL OR budget >= 0),
 status VARCHAR(30) NOT NULL DEFAULT 'PENDING' CHECK (status IN
   ('PENDING','ACCEPTED','DECLINED','EXPIRED','CLOSED_BY_CONFLICT','CANCELLED_BY_CLIENT')),
 response_due_at DATETIME(6) NOT NULL,
 decline_reason VARCHAR(30) CHECK (decline_reason IS NULL OR decline_reason IN
   ('SCHEDULE','TOPIC_MISMATCH','TERMS_MISMATCH','OTHER')),
 decline_note VARCHAR(300),
 responded_at DATETIME(6),
 -- 같은 섭외자 -> 같은 강사 PENDING 1건만. 끝난 요청은 NULL 이라 유니크 검사에서 빠짐
 pending_guard TINYINT AS (CASE WHEN status = 'PENDING' THEN 1 END) STORED,
 CONSTRAINT ck_not_self CHECK (client_id <> instructor_id),
 CONSTRAINT ck_decline CHECK ((status = 'DECLINED') = (decline_reason IS NOT NULL)),
 UNIQUE KEY uk_one_pending (client_id, instructor_id, pending_guard),
 UNIQUE KEY uk_req_instructor (id, instructor_id),
 UNIQUE KEY uk_req_parties (id, instructor_id, client_id),
 INDEX idx_req_inbox (instructor_id, status, response_due_at),
 INDEX idx_req_mine (client_id, status, id),
 INDEX idx_req_expiry (status, response_due_at),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 FOREIGN KEY (client_id) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 FOREIGN KEY (instructor_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 희망 일정 (결정 005 D5: 최대 개수는 설정값, 순위 1부터)
CREATE TABLE booking_request_slots (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 request_id BIGINT NOT NULL,
 instructor_id BIGINT NOT NULL COMMENT '겹침 조회용. 요청의 강사와 같아야 함(복합 FK)',
 preference_rank TINYINT NOT NULL CHECK (preference_rank >= 1),
 starts_at DATETIME(6) NOT NULL,
 ends_at DATETIME(6) NOT NULL,
 status VARCHAR(30) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SELECTED','RELEASED','CLOSED_BY_CONFLICT')),
 CONSTRAINT ck_slot_range CHECK (ends_at > starts_at),
 UNIQUE KEY uk_slot_rank (request_id, preference_rank),
 UNIQUE KEY uk_slot_request (id, request_id),
 INDEX idx_slot_overlap (instructor_id, status, starts_at),
 FOREIGN KEY (request_id, instructor_id) REFERENCES booking_requests(id, instructor_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 확정 일정 = 강사 캘린더 (결정 006, 010)
CREATE TABLE bookings (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 request_id BIGINT NOT NULL,
 slot_id BIGINT NOT NULL,
 instructor_id BIGINT NOT NULL,
 client_id BIGINT NOT NULL,
 starts_at DATETIME(6) NOT NULL,
 ends_at DATETIME(6) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED','COMPLETED','CANCELLED')),
 confirmed_at DATETIME(6) NOT NULL,
 completed_at DATETIME(6),
 cancelled_at DATETIME(6),
 cancelled_by BIGINT,
 -- 예비 방어: 같은 강사·같은 시작 시각의 유효 확정은 1건만 (부분 겹침은 강사 행 잠금이 막음, 결정 006)
 active_guard TINYINT AS (CASE WHEN status <> 'CANCELLED' THEN 1 END) STORED,
 CONSTRAINT ck_booking_range CHECK (ends_at > starts_at),
 UNIQUE KEY uk_booking_request (request_id),
 UNIQUE KEY uk_booking_slot (slot_id),
 UNIQUE KEY uk_same_start (instructor_id, starts_at, active_guard),
 INDEX idx_booking_calendar (instructor_id, status, starts_at),
 INDEX idx_booking_client (client_id, starts_at),
 INDEX idx_booking_done (status, ends_at),
 FOREIGN KEY (request_id, instructor_id, client_id) REFERENCES booking_requests(id, instructor_id, client_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 FOREIGN KEY (slot_id, request_id) REFERENCES booking_request_slots(id, request_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 FOREIGN KEY (cancelled_by) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 상태 이력: 전이마다 같은 트랜잭션에서 1행 (결정 010)
CREATE TABLE booking_status_history (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 entity_type VARCHAR(10) NOT NULL CHECK (entity_type IN ('REQUEST','SLOT','BOOKING')),
 entity_id BIGINT NOT NULL,
 from_status VARCHAR(30),
 to_status VARCHAR(30) NOT NULL,
 reason VARCHAR(60),
 actor_type VARCHAR(12) NOT NULL CHECK (actor_type IN ('CLIENT','INSTRUCTOR','SYSTEM')),
 actor_id BIGINT,
 occurred_at DATETIME(6) NOT NULL,
 CONSTRAINT ck_actor CHECK ((actor_type = 'SYSTEM') = (actor_id IS NULL)),
 INDEX idx_history (entity_type, entity_id, id),
 FOREIGN KEY (actor_id) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
