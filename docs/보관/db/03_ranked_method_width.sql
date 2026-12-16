-- Apply to an existing MVP database. Fresh databases use the updated 02 script.
ALTER TABLE ranked_recruitments MODIFY COLUMN method VARCHAR(32) NOT NULL;
