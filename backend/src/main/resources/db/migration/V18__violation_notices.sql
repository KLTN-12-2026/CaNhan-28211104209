ALTER TABLE incident_cases ADD COLUMN notice_number VARCHAR(1500);
ALTER TABLE incident_cases ADD COLUMN issuing_authority VARCHAR(1500);
ALTER TABLE incident_cases ADD COLUMN violation_act VARCHAR(1500);
ALTER TABLE incident_cases ADD COLUMN fine_amount BIGINT;
ALTER TABLE incident_cases ADD COLUMN fine_due_date DATE;
ALTER TABLE incident_cases ADD COLUMN fine_payment_status VARCHAR(30);
ALTER TABLE incident_cases ADD COLUMN fine_payment_evidence VARCHAR(1500);
ALTER TABLE incident_cases ADD COLUMN email_sent_at TIMESTAMP(6);
ALTER TABLE incident_cases ADD CONSTRAINT ck_incident_fine CHECK (
 (notice_number IS NULL AND issuing_authority IS NULL AND violation_act IS NULL AND fine_amount IS NULL AND fine_due_date IS NULL AND fine_payment_status IS NULL AND fine_payment_evidence IS NULL AND email_sent_at IS NULL)
 OR (kind = 'VIOLATION' AND notice_number IS NOT NULL AND issuing_authority IS NOT NULL AND violation_act IS NOT NULL AND fine_amount IS NOT NULL AND fine_amount > 0 AND fine_due_date IS NOT NULL AND fine_payment_status IS NOT NULL AND fine_payment_status IN ('UNPAID','CUSTOMER_PAID','COMPANY_PAID') AND (fine_payment_status = 'UNPAID' OR fine_payment_evidence IS NOT NULL))
);
