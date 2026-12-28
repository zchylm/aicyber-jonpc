-- Match early delivery events without scanning the full history on every send.
CREATE INDEX transactional_email_events_message_idx
    ON transactional_email_webhook_events (provider_message_id, received_at, event_id);
