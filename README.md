## MTConnect Module for Ignition 8.3

Read-only MTConnect integration that polls MTConnect agents and exposes data as
Ignition tags via a managed tag provider.

### Features
- Self-contained Gateway UI under Connections > MTConnect
- Create, update, and delete MTConnect connections
- Status page with connection health, backoff, and observed tag counts
- Device discovery and one-click "Use Device" selection
- Managed tag provider per connection

### Installation
1. Build the module locally with `./gradlew clean test :mtconnect-build:build`.
2. Sign the generated module with `./scripts/sign-module.sh`.
3. Install the signed `.modl` from `mtconnect-build/build/` in the Ignition Gateway.

### Configuration
1. Go to Connections > MTConnect > Connections.
2. Create a connection with:
	- Agent URL (for example `http://mtconnect.mazakcorp.com:5610`)
	- Optional Device Name (leave blank to load devices)
	- Poll Interval (ms)
	- Tag Provider name
3. Go to Connections > MTConnect > Status.
4. Click "Load Devices" and then "Use <Device>" to filter to a specific device.

### Notes
- The module discovers tags with `/probe` and reads the latest values from `/current`. It refreshes the model after a reconnect, an agent or model revision change, and periodically for older agents. A refresh can add or retire tags.
- Values carry the agent's observation timestamp when present. Missing observations retain their last value with stale quality. An unavailable value, an invalid value, and a disconnected agent have distinct qualities. Concurrent fault and warning messages are combined in the existing condition tag.
- Connections can share a provider when their paths are disjoint. A conflicting path appears in connection status. Choose a distinct provider name or a device filter to resolve the conflict. Unique device, component, and data item paths keep their existing names.
- The status page shows observed and configured tag counts, the last poll attempt, and the last successful poll.

### Development
Requires JDK 17.

Build:
```
./gradlew clean test :mtconnect-build:build
./scripts/sign-module.sh
```

The Gradle build creates `mtconnect-build/build/mtconnect.unsigned.modl`; the signing script creates `mtconnect-build/build/mtconnect.modl`. If signing material does not exist yet, the script creates a simple self-signed certificate under `certs/`; those files are ignored by git. Keep the same generated files if you want future builds to use the same certificate, so Ignition users only need to accept that certificate once.

Verify the module contains the signing payload:
```
unzip -l mtconnect-build/build/mtconnect.modl | grep -E 'certificates.p7b|signatures.properties'
```

Run the parser and polling regression tests:
```
./gradlew test
```

### Release (GitHub Actions)
- Configure the repository's release signing secrets before pushing a tag that matches `moduleVersion`, such as `v0.1.4`. Use the same release certificate across versions.
- Set `MODULE_SIGNING_KEYSTORE_BASE64` to the base64-encoded keystore, `MODULE_SIGNING_CHAIN_BASE64` to the base64-encoded PKCS#7 certificate chain, and set `MODULE_SIGNING_ALIAS` and `MODULE_SIGNING_PASSWORD` for that key. The signing tool uses the same password for the keystore and key entry.
- Gateways upgrading from a release signed with a different certificate will prompt for trust of the new certificate.
- The release workflow creates a draft. Verify the signed download, test polling and recovery on an isolated Gateway, then publish and confirm the public checksum matches the tested file.

### Contributing
See `CONTRIBUTING.md`.

### License
Licensed under the MIT License. See `LICENSE`.
