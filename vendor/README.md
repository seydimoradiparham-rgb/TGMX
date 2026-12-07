# Android upstream source

The official Telegram Android source is tracked as a Git submodule at `vendor/telegram-android`.

- Upstream: https://github.com/TelegramMessenger/Telegram-Android
- Pinned revision: `7606ec2c479e52973bb7f6bee76ce30dfa925370`
- Upstream license: GPL-2.0
- Upstream branch at pin time: `master`

The submodule is pinned to a commit rather than following a moving branch. Review upstream changes before updating the pin. Initialize it with:

```bash
git submodule update --init --recursive
```

This is source vendoring only. It does **not** make the Android app an independent TGMX messenger yet. The upstream app is coupled to Telegram's API/MTProto and Telegram-specific services; the TGMX transport, identity, sync, media, and push layers still need to replace those dependencies. Never configure a production TGMX build to contact Telegram services.

Preserve the upstream copyright and GPL notices. Any distributed derivative must satisfy the applicable GPL-2.0 obligations, including providing corresponding source as required. Use TGMX's own package identity, artwork, name, and visual branding.
