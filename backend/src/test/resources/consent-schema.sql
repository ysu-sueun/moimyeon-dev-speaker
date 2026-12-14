DROP ALL OBJECTS;
CREATE TABLE users(id BIGINT PRIMARY KEY, role VARCHAR(20));
CREATE TABLE courses(id BIGINT AUTO_INCREMENT PRIMARY KEY,host_id BIGINT,title VARCHAR(100),description TEXT,category VARCHAR(30),region VARCHAR(50),address_detail VARCHAR(255),price INT,min_capacity INT,max_capacity INT,status VARCHAR(20) DEFAULT 'RECRUITING');
CREATE TABLE course_slots(id BIGINT AUTO_INCREMENT PRIMARY KEY,course_id BIGINT,starts_at TIMESTAMP,ends_at TIMESTAMP,decision_at TIMESTAMP,status VARCHAR(20) DEFAULT 'OPEN',active_count INT DEFAULT 0,UNIQUE(id,course_id),FOREIGN KEY(course_id) REFERENCES courses(id));
CREATE TABLE ranked_recruitments(course_id BIGINT PRIMARY KEY,closes_at TIMESTAMP,max_open INT,method VARCHAR(32),decided_at TIMESTAMP,flow_version INT DEFAULT 1,phase VARCHAR(20) DEFAULT 'RECRUITING',finalized_at TIMESTAMP,FOREIGN KEY(course_id) REFERENCES courses(id));
CREATE TABLE ranked_candidates(slot_id BIGINT PRIMARY KEY,label VARCHAR(100),minimum INT,capacity INT,FOREIGN KEY(slot_id) REFERENCES course_slots(id));
CREATE TABLE ranked_sessions(slot_id BIGINT,session_no INT,starts_at TIMESTAMP,ends_at TIMESTAMP,PRIMARY KEY(slot_id,session_no),FOREIGN KEY(slot_id) REFERENCES ranked_candidates(slot_id));
CREATE TABLE ranked_applications(id BIGINT AUTO_INCREMENT PRIMARY KEY,course_id BIGINT,user_id BIGINT,allow_move BOOLEAN,receive_proposals BOOLEAN DEFAULT FALSE,state VARCHAR(20),assigned_slot_id BIGINT,payment_due_at TIMESTAMP,UNIQUE(course_id,user_id),FOREIGN KEY(assigned_slot_id,course_id) REFERENCES course_slots(id,course_id));
CREATE TABLE ranked_preferences(id BIGINT AUTO_INCREMENT PRIMARY KEY,application_id BIGINT,slot_id BIGINT,preference_rank INT,auto_confirm BOOLEAN DEFAULT FALSE,withdrawn BOOLEAN DEFAULT FALSE,UNIQUE(application_id,slot_id),FOREIGN KEY(application_id) REFERENCES ranked_applications(id),FOREIGN KEY(slot_id) REFERENCES ranked_candidates(slot_id));
CREATE TABLE ranked_payments(application_id BIGINT PRIMARY KEY,amount INT,state VARCHAR(20),FOREIGN KEY(application_id) REFERENCES ranked_applications(id));
CREATE TABLE ranked_assignment_events(id BIGINT AUTO_INCREMENT PRIMARY KEY,application_id BIGINT,from_slot_id BIGINT,to_slot_id BIGINT,occurred_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE ranked_offers(id BIGINT AUTO_INCREMENT PRIMARY KEY,application_id BIGINT,source_slot_id BIGINT,target_slot_id BIGINT,state VARCHAR(20) DEFAULT 'PENDING',expires_at TIMESTAMP,responded_at TIMESTAMP,created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,FOREIGN KEY(application_id) REFERENCES ranked_applications(id));
INSERT INTO users VALUES(1,'HOST'),(2,'USER'),(3,'USER'),(4,'USER'),(5,'USER');

CREATE TABLE ranked_decision_notes(slot_id BIGINT PRIMARY KEY,reason VARCHAR(40) NOT NULL,decided_at TIMESTAMP NOT NULL);
