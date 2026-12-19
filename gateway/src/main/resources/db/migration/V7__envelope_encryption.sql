-- v0.4: envelope encryption. Each secret gets its own data key; the data key is kept only
-- wrapped (encrypted) by the key provider: toolgate's master key, or a key in HashiCorp Vault
-- that never leaves Vault. key_version 1 rows (encrypted directly with the master key) keep
-- working and move to the new format on the next key rotation.
ALTER TABLE stored_secret ADD COLUMN wrapped_key TEXT;
ALTER TABLE stored_secret ADD COLUMN key_ref VARCHAR(200);
