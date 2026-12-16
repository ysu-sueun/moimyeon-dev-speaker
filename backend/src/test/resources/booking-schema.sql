-- H2(MODE=MySQL)용 섭외 테이블. db/07_instructor_booking.sql·08_speaker_profile.sql 을 H2 문법으로 옮긴 것이다.
-- 같은 시나리오를 MySqlBookingInstructorIT 가 실제 db/01~07 로 다시 돌려 이 파일이 실제 DDL 과 어긋나는지 잡는다.
DROP ALL OBJECTS;
CREATE TABLE users(
 id BIGINT AUTO_INCREMENT PRIMARY KEY, email VARCHAR(255) NOT NULL UNIQUE, password_hash VARCHAR(100) NOT NULL,
 name VARCHAR(50) NOT NULL, phone VARCHAR(20), role VARCHAR(20) NOT NULL DEFAULT 'USER', host_bio VARCHAR(500));
CREATE TABLE instructor_profiles(
 user_id BIGINT NOT NULL PRIMARY KEY, intro VARCHAR(1000) NOT NULL, main_topics VARCHAR(300) NOT NULL,
 career_summary VARCHAR(1000) NOT NULL, job_title VARCHAR(30), lecture_history VARCHAR(500),
 base_sido VARCHAR(20) NOT NULL, base_sigungu VARCHAR(30),
 fee_type VARCHAR(20) NOT NULL, fee_amount INT, CONSTRAINT ck_fee_type CHECK (fee_type IN ('HOURLY','PER_LECTURE','NEGOTIABLE')),
 contact_phone VARCHAR(20) NOT NULL, contact_email VARCHAR(255) NOT NULL,
 CONSTRAINT ck_fee CHECK ((fee_type = 'NEGOTIABLE' AND fee_amount IS NULL) OR (fee_type <> 'NEGOTIABLE' AND fee_amount IS NOT NULL AND fee_amount >= 0)),
 FOREIGN KEY (user_id) REFERENCES users(id));
CREATE TABLE instructor_fields(user_id BIGINT NOT NULL, field_code VARCHAR(30) NOT NULL, PRIMARY KEY(user_id, field_code),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id));
-- db/08 (결정 021 H)
CREATE TABLE instructor_specialties(user_id BIGINT NOT NULL, field_code VARCHAR(30) NOT NULL, tag VARCHAR(20) NOT NULL,
 PRIMARY KEY(user_id, field_code, tag), FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id));
CREATE TABLE instructor_regions(user_id BIGINT NOT NULL, sido VARCHAR(20) NOT NULL, sigungu VARCHAR(30) NOT NULL DEFAULT '*',
 PRIMARY KEY(user_id, sido, sigungu), FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id));
CREATE TABLE availability_rules(id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
 weekday TINYINT NOT NULL CHECK (weekday BETWEEN 1 AND 7), start_time TIME NOT NULL, end_time TIME NOT NULL,
 CONSTRAINT ck_rule_range CHECK (end_time > start_time), FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id));
CREATE TABLE schedule_blocks(id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL,
 kind VARCHAR(20) NOT NULL CHECK (kind IN ('EXTERNAL_LECTURE','PERSONAL')), starts_at TIMESTAMP(6) NOT NULL, ends_at TIMESTAMP(6) NOT NULL,
 memo VARCHAR(200), CONSTRAINT ck_block_range CHECK (ends_at > starts_at), FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id));
CREATE TABLE booking_requests(id BIGINT AUTO_INCREMENT PRIMARY KEY, client_id BIGINT NOT NULL, instructor_id BIGINT NOT NULL,
 org_name VARCHAR(100) NOT NULL, contact_name VARCHAR(50) NOT NULL, contact_phone VARCHAR(20) NOT NULL, topic VARCHAR(200) NOT NULL,
 request_note VARCHAR(2000), audience VARCHAR(100) NOT NULL, expected_headcount INT NOT NULL CHECK (expected_headcount > 0),
 sido VARCHAR(20) NOT NULL, sigungu VARCHAR(30) NOT NULL, address_detail VARCHAR(255) NOT NULL, budget INT CHECK (budget IS NULL OR budget >= 0),
 status VARCHAR(30) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACCEPTED','DECLINED','EXPIRED','CLOSED_BY_CONFLICT','CANCELLED_BY_CLIENT')),
 response_due_at TIMESTAMP(6) NOT NULL, decline_reason VARCHAR(30), decline_note VARCHAR(300), responded_at TIMESTAMP(6),
 pending_guard TINYINT GENERATED ALWAYS AS (CASE WHEN status = 'PENDING' THEN 1 END),
 CONSTRAINT ck_not_self CHECK (client_id <> instructor_id),
 CONSTRAINT ck_decline CHECK ((status = 'DECLINED') = (decline_reason IS NOT NULL)),
 CONSTRAINT uk_one_pending UNIQUE (client_id, instructor_id, pending_guard),
 CONSTRAINT uk_req_instructor UNIQUE (id, instructor_id), CONSTRAINT uk_req_parties UNIQUE (id, instructor_id, client_id),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (client_id) REFERENCES users(id), FOREIGN KEY (instructor_id) REFERENCES instructor_profiles(user_id));
CREATE TABLE booking_request_slots(id BIGINT AUTO_INCREMENT PRIMARY KEY, request_id BIGINT NOT NULL, instructor_id BIGINT NOT NULL,
 preference_rank TINYINT NOT NULL CHECK (preference_rank >= 1), starts_at TIMESTAMP(6) NOT NULL, ends_at TIMESTAMP(6) NOT NULL,
 status VARCHAR(30) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SELECTED','RELEASED','CLOSED_BY_CONFLICT')),
 CONSTRAINT ck_slot_range CHECK (ends_at > starts_at), CONSTRAINT uk_slot_rank UNIQUE (request_id, preference_rank),
 CONSTRAINT uk_slot_request UNIQUE (id, request_id),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (request_id, instructor_id) REFERENCES booking_requests(id, instructor_id));
CREATE TABLE bookings(id BIGINT AUTO_INCREMENT PRIMARY KEY, request_id BIGINT NOT NULL, slot_id BIGINT NOT NULL,
 instructor_id BIGINT NOT NULL, client_id BIGINT NOT NULL, starts_at TIMESTAMP(6) NOT NULL, ends_at TIMESTAMP(6) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED','COMPLETED','CANCELLED')),
 confirmed_at TIMESTAMP(6) NOT NULL, completed_at TIMESTAMP(6), cancelled_at TIMESTAMP(6), cancelled_by BIGINT,
 active_guard TINYINT GENERATED ALWAYS AS (CASE WHEN status <> 'CANCELLED' THEN 1 END),
 CONSTRAINT ck_booking_range CHECK (ends_at > starts_at),
 CONSTRAINT uk_booking_request UNIQUE (request_id), CONSTRAINT uk_booking_slot UNIQUE (slot_id),
 CONSTRAINT uk_same_start UNIQUE (instructor_id, starts_at, active_guard),
 FOREIGN KEY (request_id, instructor_id, client_id) REFERENCES booking_requests(id, instructor_id, client_id),
 created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (slot_id, request_id) REFERENCES booking_request_slots(id, request_id));
CREATE TABLE booking_status_history(id BIGINT AUTO_INCREMENT PRIMARY KEY,
 entity_type VARCHAR(10) NOT NULL CHECK (entity_type IN ('REQUEST','SLOT','BOOKING')), entity_id BIGINT NOT NULL,
 from_status VARCHAR(30), to_status VARCHAR(30) NOT NULL, reason VARCHAR(60),
 actor_type VARCHAR(12) NOT NULL CHECK (actor_type IN ('CLIENT','INSTRUCTOR','SYSTEM')), actor_id BIGINT, occurred_at TIMESTAMP(6) NOT NULL,
 CONSTRAINT ck_actor CHECK ((actor_type = 'SYSTEM') = (actor_id IS NULL)), FOREIGN KEY (actor_id) REFERENCES users(id));
