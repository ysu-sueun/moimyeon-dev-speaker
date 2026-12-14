CREATE TABLE IF NOT EXISTS ranked_recruitments (
  course_id BIGINT PRIMARY KEY,
  closes_at DATETIME(6) NOT NULL,
  max_open INT NOT NULL,
  method VARCHAR(32) NOT NULL,
  decided_at DATETIME(6),
  INDEX (decided_at,closes_at,course_id),
  FOREIGN KEY (course_id) REFERENCES courses(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_candidates (
  slot_id BIGINT PRIMARY KEY,
  label VARCHAR(100) NOT NULL,
  minimum INT NOT NULL,
  capacity INT NOT NULL,
  FOREIGN KEY (slot_id) REFERENCES course_slots(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_sessions (
  slot_id BIGINT NOT NULL,
  session_no INT NOT NULL,
  starts_at DATETIME(6) NOT NULL,
  ends_at DATETIME(6) NOT NULL,
  PRIMARY KEY (slot_id,session_no),
  FOREIGN KEY (slot_id) REFERENCES ranked_candidates(slot_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_applications (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  course_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  allow_move BOOLEAN NOT NULL,
  state VARCHAR(20) NOT NULL,
  assigned_slot_id BIGINT,
  payment_due_at DATETIME(6),
  UNIQUE (course_id,user_id),
  INDEX (course_id,state,payment_due_at),
  INDEX (state,payment_due_at,course_id),
  FOREIGN KEY (course_id) REFERENCES ranked_recruitments(course_id),
  FOREIGN KEY (user_id) REFERENCES users(id),
  FOREIGN KEY (assigned_slot_id,course_id) REFERENCES course_slots(id,course_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_preferences (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  application_id BIGINT NOT NULL,
  slot_id BIGINT NOT NULL,
  preference_rank INT NOT NULL,
  UNIQUE (application_id,slot_id),
  INDEX (slot_id,id),
  FOREIGN KEY (application_id) REFERENCES ranked_applications(id),
  FOREIGN KEY (slot_id) REFERENCES ranked_candidates(slot_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_payments (
  application_id BIGINT PRIMARY KEY,
  amount INT NOT NULL,
  state VARCHAR(20) NOT NULL,
  FOREIGN KEY (application_id) REFERENCES ranked_applications(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS ranked_assignment_events (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  application_id BIGINT NOT NULL,
  from_slot_id BIGINT,
  to_slot_id BIGINT,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX (application_id,id),
  FOREIGN KEY (application_id) REFERENCES ranked_applications(id)
) ENGINE=InnoDB;
