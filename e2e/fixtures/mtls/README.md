# mTLS e2e fixture

`client.crt` / `client.key` are a **test-only**, self-signed client certificate and its unencrypted
PKCS#8 RSA key (`CN=accessflow-e2e-client`, valid until 2126), used by
`tests/api-connector-credentials.spec.ts` to paste an mTLS pair into the connector form. They protect
nothing and are committed on purpose. Regenerate with:

```bash
openssl req -x509 -newkey rsa:2048 -nodes -keyout client.key -out client.crt -days 36500 \
  -subj "/CN=accessflow-e2e-client/O=AccessFlow E2E"
```
