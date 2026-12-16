-- 모이면 강사 섭외 | MySQL 8.4 / InnoDB / Asia/Seoul
-- 07 다음에 한 번 실행합니다. 기존 열·표는 바꾸거나 지우지 않고 더하기만 합니다.
-- 결정 기록: docs/decisions/021 (speaker-app 디자인 통합: 직업·활동, 출강 사례, 세부 분야)
SET NAMES utf8mb4;
SET time_zone = '+09:00';

-- 직업·활동, 출강 사례 (결정 021 G). 기존 강사 행이 있으므로 NULL 허용, 새로 저장할 때 직업·활동은 서비스가 필수로 받는다.
ALTER TABLE instructor_profiles
 ADD COLUMN job_title VARCHAR(30) NULL COMMENT '직업·활동' AFTER career_summary,
 ADD COLUMN lecture_history VARCHAR(500) NULL COMMENT '출강 사례' AFTER job_title,
 ADD INDEX idx_job_title (job_title, user_id);

-- 세부 분야 (결정 021 H). 강사가 고른 분야(instructor_fields)마다 자유 입력 태그를 붙인다.
CREATE TABLE instructor_specialties (
 user_id BIGINT NOT NULL,
 field_code VARCHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 tag VARCHAR(20) NOT NULL,
 PRIMARY KEY (user_id, field_code, tag),
 INDEX idx_specialty_tag (tag, user_id),
 FOREIGN KEY (user_id) REFERENCES instructor_profiles(user_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
