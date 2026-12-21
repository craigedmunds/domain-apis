# POC Test Keys — NOT FOR PRODUCTION

`dds-client-signing.key` / `dds-client-signing.crt` is a self-signed RSA-2048
keypair generated solely for this POC, to demonstrate signed SAML assertions
over WS-Security:

- The **private key** is used by the Domain API (the "client") to sign the
  SAML assertion it builds with OpenSAML before calling the Duty Deferment
  Service.
- The **public certificate** is used by the DDS mock server to verify that
  signature.

Generated with:

```bash
openssl req -x509 -newkey rsa:2048 -keyout dds-client-signing.key \
  -out dds-client-signing.crt -days 3650 -nodes \
  -subj "/CN=dds-client-poc/O=Domain APIs POC/C=GB"
```

This keypair is checked into the repo deliberately, for POC reproducibility
only. It must never be reused for anything real — a real integration would
provision this via a proper PKI/secrets process (see
`.ai/steering/secret-management.md`).
