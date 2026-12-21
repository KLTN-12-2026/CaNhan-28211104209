-- NV7 (21/12/2026): registration inspection and compulsory insurance expiry of each car; NULL = not entered yet (car cannot be rented).
ALTER TABLE vehicles ADD COLUMN inspection_expires_on DATE;
ALTER TABLE vehicles ADD COLUMN insurance_expires_on DATE;
