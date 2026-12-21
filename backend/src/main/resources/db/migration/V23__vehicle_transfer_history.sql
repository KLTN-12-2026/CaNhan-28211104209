-- NV6 (21/12/2026): Admin records a car moved between branches; history kept as JSON on the car (30/30 tables).
ALTER TABLE vehicles ADD COLUMN transfer_history TEXT;
