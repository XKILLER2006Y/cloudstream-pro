# Security Policy

## Supported Versions

| Version | Supported | Notes |
| --- | --- | --- |
| `4.9.x` (Latest Stable & Rolling Pre-release) | ✅ Active | Receives security patches, dependency updates, and signed builds |
| `< 4.9.0` | ❌ Unsupported | Upgrade to the latest release on [GitHub Releases](https://github.com/XKILLER2006Y/cloudstream-pro/releases) |

---

## Reporting a Vulnerability

**Please do NOT open public GitHub Issues for security vulnerabilities.**

Instead, report vulnerabilities privately through GitHub Security Advisories:

- 👉 **[Open a Private Security Advisory](https://github.com/XKILLER2006Y/cloudstream-pro/security/advisories/new)**

Please include:
1. Affected component or file path (`app`, `library`, `shared`, or CI workflow).
2. Clear reproduction steps or proof-of-concept.
3. Potential impact (e.g., credential/token exposure, TLS bypass, arbitrary file write, intent hijacking).

We aim to acknowledge reports within **48 hours** and ship verified fixes promptly with credit if desired.

---

## Security & Supply-Chain Architecture

CloudStream Pro incorporates hardened networking, playback, and release-verification controls (Waves 1–4 audit):

- **Release Verification:** Official APKs include `SHA256SUMS.txt` checksums and cryptographic **GitHub Build Provenance Attestations** (`gh attestation verify <apk> --owner XKILLER2006Y`).
- **TLS & Cache Isolation:** Enforced TLS validation in Ghost Scanner probes; isolated `ignoreSSL` OkHttp clients from the verified HTTP disk cache.
- **Scoped HLS AES-128 Key Headers:** Sensitive `Authorization` and `Cookie` headers are restricted strictly to matching origins with HTTP 2xx and 16-byte key validation.
- **Multi-Tier DoH DNS Hardening:** Failover chain (`Cloudflare → Google → AdGuard → Quad9 → System`) with IPv4/IPv6 bogon & ISP sinkhole rejection.
- **Automated Scanning:** GitHub **CodeQL** SAST, **Dependency Review**, **Secret Scanning + Push Protection**, and **Dependabot Security Updates** continuously guard `main`.

---

## Accepted Risk: Biometric Prompt Is a Local UI Gate

GitHub CodeQL alert [#1](https://github.com/XKILLER2006Y/cloudstream-pro/security/code-scanning/1) (`java/android/insecure-local-authentication`) reports that `BiometricAuthenticator` uses `BiometricPrompt` without a `CryptoObject` at `app/src/main/java/com/lagradost/cloudstream3/utils/BiometricAuthenticator.kt:56`. This is accepted, not an oversight:

- The prompt gates local UI entry (profile selection and account settings). It does not protect a cryptographic key, token, or server credential, and the app stores no secret behind it.
- The flow deliberately allows the device credential as a fallback on Android 11+, so binding the prompt to a biometric-only Keystore key would narrow the supported flow without protecting any data.
- The threat model is a person holding an unlocked device. A rooted device or a modified APK can bypass any client-side UI gate, with or without a `CryptoObject`.

The alert is dismissed as "won't fix" in GitHub code scanning. If profiles or tokens are later protected by a Keystore-backed key, the prompt should be bound to that key's `CryptoObject`.
