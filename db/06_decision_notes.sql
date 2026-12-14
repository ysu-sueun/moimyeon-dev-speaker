-- Existing DB: apply once after 05_mock_pg.sql. No existing rows are deleted.
CREATE TABLE IF NOT EXISTS ranked_decision_notes (
 slot_id BIGINT PRIMARY KEY,
 reason VARCHAR(40) NOT NULL,
 decided_at DATETIME(6) NOT NULL,
 FOREIGN KEY (slot_id) REFERENCES ranked_candidates(slot_id)
) ENGINE=InnoDB;
