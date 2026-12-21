-- V22 (NV3, 21/12/2026): vehicle condition photos. No new table (30/30): three nullable JSON text columns.
-- vehicles.condition_photos: the current published set shown to signed-in users.
-- bookings.condition_set: the set taken for this booking's handover or return, with the customer's response.
-- vehicle_handover_records.condition_photos: the set copied into the record when the car changed hands; never edited.
-- Rows written before V22 keep NULL: "no photos recorded".
ALTER TABLE vehicles ADD COLUMN condition_photos TEXT;
ALTER TABLE bookings ADD COLUMN condition_set TEXT;
ALTER TABLE vehicle_handover_records ADD COLUMN condition_photos TEXT;
