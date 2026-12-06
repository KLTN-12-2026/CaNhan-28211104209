ALTER TABLE incident_cases ADD COLUMN claim_due_date DATE;
ALTER TABLE incident_cases ADD COLUMN claim_payment_status VARCHAR(30);
ALTER TABLE incident_cases ADD COLUMN claim_payment_evidence VARCHAR(1500);
ALTER TABLE incident_cases ADD COLUMN claim_settled_at TIMESTAMP(6);
ALTER TABLE incident_cases ADD COLUMN claim_email_sent_at TIMESTAMP(6);
ALTER TABLE incident_cases ADD CONSTRAINT ck_incident_claim_settlement CHECK (
 (claim_payment_status IS NULL AND claim_payment_evidence IS NULL AND claim_settled_at IS NULL)
 OR (claim_payment_status IS NOT NULL AND claim_payment_status IN ('CUSTOMER_PAID','WAIVED') AND claim_payment_evidence IS NOT NULL AND claim_settled_at IS NOT NULL AND requested_amount > 0)
);
