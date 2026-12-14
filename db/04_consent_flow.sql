-- Existing databases: apply once after 03_ranked_method_width.sql.
-- Legacy recruitments retain flow_version=1.
ALTER TABLE ranked_recruitments
  MODIFY COLUMN method VARCHAR(32) NOT NULL,
  ADD COLUMN flow_version INT NOT NULL DEFAULT 1,
  ADD COLUMN phase VARCHAR(20) NOT NULL DEFAULT 'RECRUITING',
  ADD COLUMN finalized_at DATETIME(6),
  ADD INDEX idx_consent_sweep(flow_version,phase,course_id);
ALTER TABLE ranked_preferences
  ADD COLUMN auto_confirm BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN withdrawn BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE ranked_applications
  ADD COLUMN receive_proposals BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE ranked_offers (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  application_id BIGINT NOT NULL,
  source_slot_id BIGINT,
  target_slot_id BIGINT NOT NULL,
  state VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  expires_at DATETIME(6) NOT NULL,
  responded_at DATETIME(6),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX idx_offer_target(target_slot_id,state,expires_at),
  INDEX idx_offer_app(application_id,state),
  FOREIGN KEY(application_id) REFERENCES ranked_applications(id),
  FOREIGN KEY(source_slot_id) REFERENCES ranked_candidates(slot_id),
  FOREIGN KEY(target_slot_id) REFERENCES ranked_candidates(slot_id)
) ENGINE=InnoDB;
UPDATE ranked_recruitments r JOIN courses c ON c.id=r.course_id SET r.phase=c.status;
