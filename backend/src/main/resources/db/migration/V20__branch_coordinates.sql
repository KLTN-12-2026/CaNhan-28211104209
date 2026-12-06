ALTER TABLE branches ADD COLUMN latitude DECIMAL(10,7);
ALTER TABLE branches ADD COLUMN longitude DECIMAL(10,7);
ALTER TABLE branches ADD CONSTRAINT ck_branch_coordinates CHECK (
 (latitude IS NULL AND longitude IS NULL)
 OR (latitude IS NOT NULL AND longitude IS NOT NULL AND latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180)
);
