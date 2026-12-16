-- Existing database: run once after 04. Real PG/card data is never stored.
CREATE TABLE gateway_checkouts (
 id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 course_id BIGINT NOT NULL, user_id BIGINT NOT NULL, amount INT NOT NULL,
 request_json TEXT NOT NULL, scenario VARCHAR(40) NOT NULL,
 state VARCHAR(24) NOT NULL DEFAULT 'PENDING', application_id BIGINT,
 active_key INT DEFAULT 1, attempts INT NOT NULL DEFAULT 0,
 next_attempt_at DATETIME(6) NOT NULL, lease_token VARCHAR(36), lease_until DATETIME(6),
 last_error VARCHAR(200), created_at DATETIME(6) NOT NULL, updated_at DATETIME(6) NOT NULL,
 UNIQUE KEY uk_checkout_active(course_id,user_id,active_key),
 INDEX idx_checkout_worker(state,next_attempt_at,lease_until),
 FOREIGN KEY(course_id) REFERENCES ranked_recruitments(course_id),
 FOREIGN KEY(user_id) REFERENCES users(id),
 FOREIGN KEY(application_id) REFERENCES ranked_applications(id),
 CHECK(amount >= 0)
) ENGINE=InnoDB;
