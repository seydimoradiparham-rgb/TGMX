# Product decisions

## Confirmed

- Product name: TGMX (working name).
- Platform: Android-first.
- Service: fully independent messaging platform, not connected to Telegram.
- Account provisioning: administrator creates an account using a phone-number identifier and gives the user a one-time TGMX activation code.
- Password: user chooses a password during first activation.
- Gifts: TGMX-native virtual gifts, managed by the service's own admin tools.
- Administration: an admin area inside the Android app, backed by server-side authorization.

## To decide before implementation

- Final visual language and how closely the chat layout should follow familiar messenger conventions.
- Phone verification policy and supported regions.
- Whether group chats, channels, voice messages, calls, and end-to-end encryption are in the first release.
- Gift expiry, restoration, transfer, and refund rules.
- Currency and payment model, if gifts will ever be sold.
- Hosting region, data retention, and operational ownership.

## Important product distinction

Visual familiarity is acceptable, but TGMX must use its own name, identity, assets, servers, account system, and service infrastructure. It must not impersonate Telegram or imply official affiliation.


## New product direction

- Use familiar messenger interaction patterns, but preserve an original TGMX visual identity and assets.
- Premium, TGMX gifts, short usernames (minimum four characters), and vanity-number inventory are first-party product features.
- Marketplace orders must retain immutable purchase and ownership events. Do not mark an asset sold based only on a client request.
- Real-money checkout requires a supported provider or a documented manual-review process. The schema currently records pending reviews; it does not process payments.
- Admin console access is server-authorized and every administrative mutation must be audited.
