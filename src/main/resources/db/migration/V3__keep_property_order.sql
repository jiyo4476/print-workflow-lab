-- PRD-13: properties come back in the order they were saved, so documents.csv keeps its columns
-- in the same order after a retry or reprint. Rows saved before this migration all get 0 and
-- keep coming back by name.

ALTER TABLE job_properties ADD COLUMN prop_order INT NOT NULL DEFAULT 0;
ALTER TABLE document_properties ADD COLUMN prop_order INT NOT NULL DEFAULT 0;
