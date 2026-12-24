# Security policy

## Supported versions

| Version | Supported |
|---------|-----------|
| 1.x     | Yes       |

## Reporting a vulnerability

Please do not open a public issue. Report it privately through GitHub:
**Security > Report a vulnerability** on this repository (private vulnerability reporting).

Include a description, steps to reproduce, the impact, and a suggested fix if you have one.
Prompt-injection bypasses, tool-guard or egress-guard escapes, cross-tenant access and secret leaks are all in scope.

## Response timeline
- Acknowledgment within 48 hours.
- Assessment within 1 week.
- Fix and release typically within 2 weeks for critical issues.

## Running it safely
1. Supply model keys through environment variables or a secret store, never in YAML. Config files name the variable.
2. Serve it over TLS, with your SSO proxy (`AGENTS_SSO_PROXY_SECRET`) or your OpenID Connect provider (`AGENTS_OIDC_*`) for sign-in; do not expose the plain HTTP port.
3. Keep the default allowlists for tool egress and the workspace path confinement.
4. Run the container as the non-root user it ships with.
5. Keep dependencies current (Dependabot is configured) and review the CodeQL and image-scan results.
