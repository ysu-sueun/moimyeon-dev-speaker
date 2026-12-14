CREATE TABLE gateway_checkouts (
 id VARCHAR(36) PRIMARY KEY, course_id BIGINT NOT NULL,user_id BIGINT NOT NULL,amount INT NOT NULL,
 request_json TEXT NOT NULL,scenario VARCHAR(40) NOT NULL,state VARCHAR(24) DEFAULT 'PENDING' NOT NULL,
 application_id BIGINT,active_key INT DEFAULT 1,attempts INT DEFAULT 0 NOT NULL,
 next_attempt_at TIMESTAMP NOT NULL,lease_token VARCHAR(36),lease_until TIMESTAMP,last_error VARCHAR(200),
 created_at TIMESTAMP NOT NULL,updated_at TIMESTAMP NOT NULL,UNIQUE(course_id,user_id,active_key),
 FOREIGN KEY(application_id) REFERENCES ranked_applications(id)
);
