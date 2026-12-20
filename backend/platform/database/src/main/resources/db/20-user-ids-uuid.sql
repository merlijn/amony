UPDATE resources SET user_id = '00000000-0000-8000-8000-000000000000' WHERE user_id = 'admin';
UPDATE collections SET user_id = '00000000-0000-8000-8000-000000000000' WHERE user_id = 'admin';
UPDATE buckets
SET settings = jsonb_set(settings, '{sync,newFilesOwner}', to_jsonb('00000000-0000-8000-8000-000000000000'::text))
WHERE settings#>>'{sync,newFilesOwner}' = 'admin';

ALTER TABLE users ALTER COLUMN id TYPE uuid USING id::uuid;
ALTER TABLE resources ALTER COLUMN user_id TYPE uuid USING user_id::uuid;
ALTER TABLE collections ALTER COLUMN user_id TYPE uuid USING user_id::uuid;

DROP SEQUENCE IF EXISTS user_id_seq;
