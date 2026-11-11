# Module signing certificates

Run this from the repository root to create a simple self-signed module signing certificate:

```bash
./scripts/create-self-signed-module-cert.sh
```

The generated keystore, PEM certificate, and PKCS7 chain are ignored by git. Keep these files for local builds that need the same certificate. Use a persistent, password-protected key for published releases and configure it through the repository secrets documented in the project README.
