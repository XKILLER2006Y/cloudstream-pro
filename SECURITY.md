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
