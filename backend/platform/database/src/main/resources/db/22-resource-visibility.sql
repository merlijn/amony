ALTER TABLE resources ADD COLUMN visibility VARCHAR(16) NOT NULL DEFAULT 'public';

ALTER TABLE resources ADD CONSTRAINT resources_visibility_chk CHECK (visibility IN ('private', 'public'));
