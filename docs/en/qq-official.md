# Official QQ bots and dual-platform binding

[简体中文](../qq-official.md)

All four ShitBot platforms can connect directly to QQ OpenAPI v2 or continue to use OneBot v11. Existing numeric QQ bindings remain valid. No additional Minecraft plugin is required.

## Adapter selection

`bot.platform` accepts `onebot` (default), `qq-official`, or `both`. Only `both` runs both adapters. `onebot.enabled` controls the OneBot adapter independently.

```yaml
bot:
  platform: "qq-official"
qq-official:
  app-id: "YOUR_NUMERIC_APP_ID"
  client-secret: "YOUR_CLIENT_SECRET"
  sandbox: false
  allow-all-groups: false
  allowed-group-openids:
    - "GROUP_OPENID_FROM_EVENT"
  direct-messages: false
  receive-all-group-messages: false
  allow-proactive-messages: false
```

The application must have WebSocket access and permission for `GROUP_AND_C2C_EVENT` (`1 << 25`). Configure the platform's required outbound IP allowlist, testing members and release/sandbox state, and add the bot to your QQ group. This implementation uses WebSocket; it does not expose a Webhook receiver for applications restricted to Webhook delivery.

After configuring credentials and reloading, have the current group owner send `@bot allowshitbot` or `@bot /allowshitbot`. ShitBot checks `author.member_role=owner` on that message, then saves and activates the current group OpenID. An empty list with `allow-all-groups: false` routes only exact enrollment commands to owner verification; other unapproved messages remain filtered. Use OpenIDs, not numeric QQ group IDs. Forwarding and startup messages use only explicitly listed destinations.

The adapter obtains and caches AccessTokens, refreshing them on demand near expiry. It retries explicit authentication rejection once. Do not put a bot QQ number in `app-id`, or a Bot Token/AccessToken in `client-secret`.

## Group enrollment

The current group owner sends `@bot allowshitbot` or `@bot /allowshitbot`. Official authorization checks only the message sender's `author.member_role=owner`; OneBot checks `sender.role=owner`. Roles from mentioned users or the bot itself do not authorize the sender.

Administrators (`admin`), ordinary members (`member`), missing or unknown roles, and direct messages cannot enroll groups. ShitBot no longer records or uses bot inviters, queries member endpoints, or accepts local administrator grants. Bots already in a group work immediately. After an ownership transfer, the next message's sender role determines authority.

A successful save adds only the current group to `qq-official.allowed-group-openids` or `onebot.allowed-group-ids`. Reception and explicit forwarding/startup targets update immediately and survive restarts. No arbitrary group argument is accepted. Duplicate enrollment does not rewrite configuration; failed saves grant no access. Enrollment grants no game commands.

The old `group-allowlist.administrators`, `group-allowlist.allow-reported-group-admins`, and `qq-official-group-inviters.yml` are no longer read and can be removed. Existing group allowlists remain valid. Remove an entry and reload to revoke group access.

### Enrollment logged as Ignored

Both command forms are accepted after stripping a verified mention of this bot. Exact enrollment requests delivered as `GROUP_MESSAGE_CREATE` reach owner verification even with general full-group processing disabled. Explicit mentions also work; other full-group messages remain filtered. All official group, full-group and C2C messages use only `author.id` for the sender. Missing or invalid IDs cause the message to be ignored; neither `member_openid` nor `user_openid` is a fallback. Display names never merge identities.

No `allow-all-groups: true` is needed. If `author.member_role=owner` is absent, the request is denied and the console shows the sender role received in this message. Have the group owner send a fresh command.

Official passive replies carry `msg_id` and `msg_seq`; QQ automatically mentions the sender. The reply body no longer prepends a literal `<@memberOpenID>`. `onebot.reply-at-sender` controls only OneBot replies.

## Dual-platform priority and coordination

When `bot.platform` is `both`, use `bot.priority` and `bot.coordination` to control which adapter handles each capability instead of sending duplicate messages:

```yaml
bot:
  platform: "both"
  priority:
    - "onebot"
    - "qq-official"
  coordination:
    game-to-group: "priority"
    group-to-game: "priority"
    server-startup: "priority"
    commands: "both"
    bind: "silent-secondary"
```

- `bot.priority`: ordered preference list (`onebot`, `qq-official`; default `[onebot, qq-official]`). Specifying one automatically appends the other as fallback.
- `game-to-group`, `group-to-game`, and `server-startup`: accept `priority` (default — selects the highest-priority connected adapter that has eligible targets, failing over on disconnect), `onebot`, `qq-official`, or `both` (useful when bots operate in separate groups).
- `commands`: governs built-in and EasyConsole commands (`online-image`, `inventory`, `profile`, `tps`, shortcuts, image templates), accepting `both` (default), `priority`, `onebot`, or `qq-official`. OneBot preserves leading `@mentions` of other users/bots so `@OfficialBot status` targets only the official bot; set `commands: "priority"` if you enable `qq-official.receive-all-group-messages` in a shared group and want a single responder.
  - With `priority` and `receive-all-group-messages` enabled, binding-dependent commands (`inventory`, `profile`, and `tps`/shortcuts/image templates that need a binding) fall back by binding: if the sender is bound on the higher-priority platform it replies immediately; if not, it waits (up to ~3 seconds) for the lower-priority platform, which replies when it finds a binding. Only when neither platform has a binding does the higher-priority platform send the "not bound" reply. The adapters share no group/user identifiers, so the two copies are paired by identical command text inside that window.
- `bind`: governs account binding coordination (`allowshitbot` group enrollment always remains per-platform):
  - `silent-secondary` (default): the highest-priority connected adapter binds and sends the reply; lower-priority connected adapters silently bind their own platform identity using a short 15-second cross-platform verification grace without sending a duplicate reply, taking over replies automatically if the primary disconnects.
  - `priority`: only the highest-priority connected adapter handles bind commands and replies.
  - `onebot` / `qq-official`: pins bind commands to that adapter.
  - `both`: both adapters bind and send their own replies (also sharing the verification code for 15 seconds across platforms).

## Login policy

`binding.login-platform` is independent of adapter selection. Rejected logins identify the required platform; customized kick messages can place `%binding_platform%` explicitly:

| Value | Requirement |
| --- | --- |
| `active` (default) | Follow the selected adapter; `both` accepts either platform |
| `qq-official` | An official bot binding is required |
| `onebot` | A numeric QQ binding is required |
| `either` | Either binding is sufficient; both are not required |

```yaml
bot:
  platform: "both"
binding:
  enabled: true
  login-platform: "either"
  player-platforms:
    H_aaa: "qq-official"
    OtherPlayer: "onebot"
```

Names and overrides are case-sensitive. Disabling `binding.enabled` still disables admission checks. Ownerless entries explicitly granted with `/shitbot whitelist add - H_aaa` remain administrative login exemptions under every policy. They grant no account ownership, inventory access or command rights.

## Adding a second platform

One exact player name can have one independent owner per platform. To add another platform after the player can already log in, an administrator runs:

```text
/shitbot whitelist code H_aaa
```

Give the code privately to that player, who uses the regular binding command through the other bot. Codes retain their expiry, attempt limits and one-time use. Successful binding consumes the code; another binding needs another code.

All platforms require `shitbot.admin` for whitelist commands:

| Command | Result |
| --- | --- |
| `whitelist get H_aaa` | Show both platform owners |
| `whitelist code H_aaa` | Issue/retrieve a live code without deleting ownership |
| `whitelist remove H_aaa` | Remove all of the player's associations and disconnect |
| `whitelist qq ACCOUNT_ID` | List characters owned by this exact identity |
| `whitelist remove-qq ACCOUNT_ID` | Remove only that owner's associations |

After removing one owner, players are disconnected only if their remaining bindings no longer satisfy admission policy. Use `/shitbot` before the commands in the table.

## Identity boundaries

Official OpenIDs cannot be converted to real QQ numbers or merged by display name:

| Source | Stored identity |
| --- | --- |
| OneBot | Numeric QQ, e.g. `123456789` |
| Official group | `qqbot:APPID:g:GROUP_OPENID:AUTHOR_ID` |
| Official C2C | `qqbot:APPID:c:AUTHOR_ID` |

`AUTHOR_ID` comes only from the sender's `author.id`, for both group and C2C messages. The top-level `id` remains the message ID used for passive replies and is stored separately.

If an old binding used an OpenID value that differs from `author.id`, an administrator must explicitly remove the old official association and issue a fresh code for rebinding. Names and different IDs never trigger automatic migration.

Applications, group contexts and C2C contexts are independent. Each player has at most one official owner, so character queries must use the official identity that performed binding. To change application or official conversation, explicitly remove the previous official association and bind again. Numeric QQ associations are preserved separately.

Both adapters share `onebot.commands`, language aliases/replies, TPS/shortcut settings and image rendering. Commands invoked with a single leading `/` (such as `/server status`, `/bind`, `/inventory`, `/profile`, `/tps`) automatically match configured aliases for official QQ slash-command menus without needing duplicate `/` entries, while explicit `/` aliases and chat forwarding prefixes remain unaffected. Ownership checks use only the sender's exact platform identity; another platform's ownership never supplies command or inventory privileges.

## Messages, media and limits

Default group reception requires mentioning the bot. Full-group events are accepted only after enabling `receive-all-group-messages` and obtaining the corresponding platform capability. Enabling `direct-messages` lets bot friends use commands in C2C; C2C content is never forwarded into game chat.

Local images upload directly. Default image size is 4 MiB. Raising `maximum-image-bytes` (up to 20 MiB) enables chunked uploads for images exceeding 4 MiB. Group and C2C uploads stay separate.

Passive replies preserve `msg_id` and increment `msg_seq`. They expire after 60 minutes, with 5 replies per group message and 4 per C2C message by default. Eligible groups can configure `group-reply-limit` up to 50. Expired, unavailable or exhausted reply contexts fail explicitly; they never become proactive sends.

Game chat and startup notices require `allow-proactive-messages: true` in addition to their regular feature switches and explicit destination groups. QQ permissions, frequency limits, moderation and recipient opt-outs still apply. Official reception does not fabricate ordinary member join/leave events; OneBot welcomes and leave-unbind continue to act only on OneBot notices.

## Shared proxy deployments and migration

Spigot `deployment.role: backend` activates neither adapter. Backends still check player admission, so keep their explicit login policy and per-player overrides consistent with the proxy. A backend can leave `bot.platform: onebot`, set `onebot.enabled: false`, and set `binding.login-platform: qq-official` without official credentials when the proxy uses only the official bot.

Schema v8 preserves old associations as `onebot`, widens account identity storage and enforces unique `(player_name, platform)` ownership. Back up the database before upgrading and stop older instances sharing it. Version 7 cannot read the upgraded schema.

Status reports show both adapter states. Existing customized status templates may add `%qq_official%`. Regular error logs use HTTP status, numeric error codes and a safe trace ID. Set top-level `debug: true` in `config.yml` and run `/shitbot reload` for `[debug] [QQ official]` diagnostics covering gateway/HTTP traffic, heartbeats, reconnection, and specific rejection reasons such as invalid `author.id`, unapproved groups, or duplicate messages. Credentials, session IDs, media credentials, upload URLs, and image Base64 are redacted; long content is truncated. Message text may still contain binding codes, so disable debug after troubleshooting.

Non-retryable gateway errors stop reconnect attempts until configuration/application state is corrected and the runtime is reloaded.

See the [official WebSocket guide](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/websocket.html), [access tokens](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/access-token.html) and [message rules](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html).

Official SDK references: [group event structure](https://github.com/tencent-connect/botpy/blob/e25f3e84bad7217357d8200a9d12939b58285b84/botpy/manage.py) and [event dispatch](https://github.com/tencent-connect/botpy/blob/e25f3e84bad7217357d8200a9d12939b58285b84/botpy/connection.py).
