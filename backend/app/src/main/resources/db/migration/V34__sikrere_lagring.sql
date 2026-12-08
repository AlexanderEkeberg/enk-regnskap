-- Bytte av autentiseringsapp: den nye hemmeligheten ligger for seg selv til den er bekreftet.
-- Før ble den gamle overskrevet med en gang, så et avbrutt bytte fjernet andre faktor fra kontoen.
ALTER TABLE totp_secrets ADD COLUMN pending_encrypted bytea;
ALTER TABLE totp_secrets ALTER COLUMN secret_encrypted DROP NOT NULL;
UPDATE totp_secrets SET pending_encrypted = secret_encrypted, secret_encrypted = NULL WHERE confirmed_at IS NULL;
ALTER TABLE totp_secrets ADD CONSTRAINT totp_secrets_confirmed
    CHECK ((confirmed_at IS NULL) = (secret_encrypted IS NULL));
