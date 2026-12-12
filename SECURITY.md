# Security Policy

## Supported Versions

| Version | Supported |
| :--- | :--- |
| `0.9.x` | Yes |
| `< 0.9.0` | No (upgrade to the latest release) |

## Reporting a Vulnerability

Please **do not** report security vulnerabilities through public GitHub issues.

Report vulnerabilities privately through GitHub Security Advisories:

- https://github.com/Max97k/PDDF/security/advisories/new

Include the affected component, reproduction steps, and potential impact. You should receive an acknowledgment within 7 days.

## Security Scope

- Offline-first Android PDF decryption and rendering (`com.max97k.pddf`), biometric/keystore handling, and local document storage.
- Third-party dependency supply chain (`CycloneDX` SBOM and `Licensee` license inventory).

## Supply-Chain & License Transparency

Releases starting with `v0.9.8` attach machine-verifiable supply-chain and license compliance artifacts to GitHub Releases:

- `pddf-v<version>-sbom.cdx.json` — CycloneDX 1.6 SBOM covering `releaseRuntimeClasspath` with component hashes and dependency graph.
- `pddf-v<version>-licenses.json` — Complete Licensee third-party artifact and SPDX license inventory (also bundled inside the Android AAB at `assets/app/cash/licensee/artifacts.json`).
- `pddf-v<version>-SHA256SUMS.txt` — SHA-256 digests for the attached compliance artifacts.
