# TGMX Admin Panel

A small, dependency-free administrator page for the account provisioning and one-time login-code workflow.

## Hosting

Serve `index.html` from the same HTTPS origin as the TGMX API, for example:

- API: `https://messenger.example.com/`
- Panel: `https://messenger.example.com/admin/`

If the panel is hosted on another origin, configure a strict CORS allowlist for that exact HTTPS origin; do not use wildcard origins with bearer-token authentication. The page defaults its API origin to its own origin and lets the administrator override it.

## Workflow

1. Create a pending account by phone number.
2. The user enters that phone number in the TGMX Android app and requests a code.
3. Refresh the panel's activation queue. The API returns each code only once and marks it as revealed.
4. Match the code to its phone number and relay it privately to that account owner.
5. The user enters the eight-digit code in the app. It expires after ten minutes and can be used once.

The panel keeps the administrator bearer token in tab-scoped session storage. Activation codes are rendered as text, not HTML. Never share screenshots or logs containing codes. This is an early admin tool; add MFA, CSRF protections for any cookie-based future auth, audit review, and deployment hardening before public production use.
