-- NV5c (21/12/2026): a car in maintenance may be replaced on a confirmed booking only when the customer agrees.
-- bookings keep the latest proposal and the closed ones (JSON); contracts keep the revision and the superseded snapshots.
-- Columns only (30/30 tables); price, deposit and recorded money of the booking never change with a swap.
ALTER TABLE bookings ADD COLUMN vehicle_swap_proposal TEXT;
ALTER TABLE bookings ADD COLUMN vehicle_swap_history TEXT;
ALTER TABLE contracts ADD COLUMN revision INTEGER DEFAULT 1 NOT NULL;
ALTER TABLE contracts ADD COLUMN revision_history TEXT;
