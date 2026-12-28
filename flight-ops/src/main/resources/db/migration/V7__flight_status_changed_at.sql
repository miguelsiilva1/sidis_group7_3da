-- Persist the timestamp of the latest flight status transition for API v3 (variant A3).
ALTER TABLE scheduled_flight ADD COLUMN status_changed_at TIMESTAMP WITH TIME ZONE;
UPDATE scheduled_flight SET status_changed_at = departure_date_time WHERE status_changed_at IS NULL;
