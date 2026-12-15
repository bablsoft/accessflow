-- #1017: client-certificate (mTLS) material for API connectors. The certificate PEM is returnable
-- config (exposed only as subject / fingerprint / not_after); the private key is AES-256-GCM
-- ciphertext, never serialized — the V102 split between plain config and *_encrypted secrets.
ALTER TABLE api_connectors
    ADD COLUMN mtls_client_cert_pem TEXT,
    ADD COLUMN mtls_client_key_encrypted TEXT;
