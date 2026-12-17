-- Encrypt sensitive at-rest fields with AAD-bound AES-256-GCM (additive; legacy plaintext
-- columns remain for old rows and are cleared on new writes).
ALTER TABLE mail_messages ADD COLUMN body_ciphertext TEXT;
ALTER TABLE mail_drafts ADD COLUMN body_ciphertext TEXT;
ALTER TABLE mail_inbound_messages ADD COLUMN raw_ciphertext TEXT;
ALTER TABLE mail_inbound_messages ADD COLUMN body_preview_ciphertext TEXT;
ALTER TABLE subscriptions ADD COLUMN amount_ciphertext TEXT;
ALTER TABLE subscriptions ADD COLUMN currency_ciphertext TEXT;
ALTER TABLE subscriptions ADD COLUMN price_history_ciphertext TEXT;
ALTER TABLE meetings ADD COLUMN summary_ciphertext TEXT;
ALTER TABLE meetings ADD COLUMN extraction_ciphertext TEXT;
