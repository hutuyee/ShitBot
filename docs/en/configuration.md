# Configuration

[简体中文](../configuration.md) | **English**

On first startup, ShitBot generates these files in its data directory:

- `config.yml`: language, updates, OneBot, forwarding, binding, database, images, and inventories.
- `commands.yml`: TPS, QQ shortcuts, advanced image commands, and the proxy/backend command channel.
- `lang/zh_CN.yml` and `lang/en_US.yml`: the main user-facing text, built-in aliases, and image text.
- `templates/default.yml`: default layouts and colors for online lists and inventory images.

The configuration files include comments. Run `/shitbot reload` after editing. Restart normally after changing the plugin JAR, Java, TLS certificates, or server software.

Every startup and `/shitbot reload` completes `config.yml`, `commands.yml`, both bundled language files, and the default image theme from the current bundled defaults, then saves the result to disk. Deleted or empty files, missing keys, and values written as `key:` or `key: null` are restored. Existing values, custom keys, and YAML comments are retained. Explicit `false`, `0`, `""`, and `[]` are preserved, and lists are never merged by position. Complete files are not rewritten. Invalid YAML is reported without replacing the original file.

The selected custom language is completed from the data directory's `lang/zh_CN.yml`, and selected custom image themes from `templates/default.yml`. Missing selected files are also created. Added fields become editable values in those files. See [Image templates](image-templates.md#template-directory) for recovery of the default advanced template draft.

Official QQ credentials, adapter selection (`onebot` / `qq-official` / `both`), dual-platform `bot.priority` / `bot.coordination` rules, and `binding.login-platform` are documented in [official bots and dual-platform binding](qq-official.md). The existing `onebot.commands` switches are shared by both adapters.

## Automatic configuration backups

Spigot, BungeeCord, Velocity, and Nukkit automatically preserve old configuration in `config-backups/` inside the plugin data directory. No additional setting is required:

- When the plugin version changes, existing `config.yml`, `commands.yml`, and all `.yml` / `.yaml` files under `lang/` and `templates/` are backed up before the first configuration load, completion, or migration. Custom languages and themes are included. Existing installations also receive a backup when this feature is first used.
- After verifying a new JAR and before replacing the installed JAR, `/shitbot update` backs up the same files. Each backend in a coordinated update creates its own backup. The new version still creates a startup backup, preserving any changes made after the update command.
- Before overwriting an existing file to add missing keys, fill `null` values, restore an empty file, or migrate legacy language text, the plugin also backs up that file, even when its version has not changed.

Each backup uses a separate `<timestamp>-<reason>-<unique-id>/` directory and retains original contents, comments, and relative paths. For example, the main configuration in a full snapshot remains `<backup-directory>/config.yml`, and a language file remains `<backup-directory>/lang/zh_CN.yml`. The log reports the full backup directory. Later backups do not overwrite or automatically delete older ones, so administrators can compare the original files with the current files and selectively restore them.

First installations and restoration of deleted files do not create empty backups for files with no previous contents. Starting or reloading the same version with complete files and no pending migration does not create repeated backups. `config-backups/last-version.txt` tracks version changes; retain it when manually removing old backup directories.

A backup failure stops the corresponding configuration write or JAR replacement and reports an error. Directories beginning with `.pending-` are incomplete backups and must not be treated as complete snapshots. To restore files, stop the server or proxy and copy the selected backed-up configuration files into the plugin data directory using their original relative paths. Configuration completion for the current version still runs on the next startup.

Automatic backups cover only the configuration files listed above. Continue to back up databases, the advanced `image-templates/` directory, and custom image assets manually as described in [Updating](updating.md).

## Language files

Use a language filename without its extension at the top level of `config.yml`:

```yaml
language: "en_US"
```

The default is `zh_CN`. To add another language, copy `lang/zh_CN.yml` or `lang/en_US.yml`, rename it (for example, `zh_TW.yml`), translate it, and set `language: "zh_TW"`. Names may contain only letters, digits, underscores, and hyphens.

The built-in `zh_CN.yml` and `en_US.yml` are each completed from their matching bundled language. Missing custom-language keys are copied from the data directory's `zh_CN.yml` and saved so you can translate the new entries directly. Preserve placeholders such as `%player%` and `%result%`. Minecraft text supports `&` color codes.

## Update notifications and automatic updates

Configure these entries in `config.yml`:

```yaml
update:
  notify: true
  auto-update: false
```

- `update.notify`: whether to announce available versions in the console and to joining administrators with `shitbot.admin`. Defaults to `true`. Disabling it also suppresses cached version reminders; manual update replies and actual automatic-update results and errors are still logged.
- `update.auto-update`: whether to download an available update after successful startup or `/shitbot reload`. Defaults to `false`. Automatic updates use the same SHA-256, signature, JAR verification, and backup steps as manual updates. A normal restart is still required to apply them.

The switches are independent, so automatic updates can run with notifications disabled. When both are `false`, startup and reload do not check releases automatically; `/shitbot update` remains available. Checks run in the background once per startup or successful reload, without periodic polling.

On BungeeCord, automatic updates reuse the `/shitbot update` workflow to update the proxy and coordinate updates for Spigot backends configured in `backend-transport.endpoints`. Backend-mode Spigot continues to receive notifications and updates through the proxy instead of checking GitHub independently; its local automatic-update switch does not block update requests from the proxy. See [Updating](updating.md) for installation and old-JAR cleanup behavior.

## Debug mode

For local debugging, enable this top-level setting:

```yaml
debug: true
```

This logs whether a OneBot token is configured, outgoing QQ request JSON, and raw incoming JSON. The configured token is redacted, and connection logs omit URL paths, user information, and query parameters. The official QQ adapter uses the same switch and logs gateway JSON, HTTP requests/responses and status codes, token refresh status, message rejection reasons, and reconnection progress with the prefix `[debug] [QQ official]`. ClientSecret, AccessToken, session IDs, media credentials, and upload URLs are redacted; image Base64 is omitted and long content is truncated. Run `/shitbot reload` or restart after changing the switch.

When advanced templates are enabled, it loads only `components/image-renderer/<version>/ShitBotRenderer-<version>.jar` in the plugin data directory and does not download the component. The version comes from `custom-image-templates.component.version`, or the current platform plugin version if empty.

Local JARs still undergo size, service entry point, and embedded version checks, but SHA-256, `.sig`, and public key verification are skipped. A missing or invalid local JAR fails immediately without falling back to a release download. Disable debug mode afterward because message content can still contain sensitive information such as binding codes.

### Migrating text from an old configuration

When loading a `config-version: 1` configuration, ShitBot automatically writes these old values to the data directory's `lang/zh_CN.yml`:

- All replies and kick messages under `messages`.
- Group welcome and server startup notice text.
- Binding, online image, and inventory command aliases and usage.
- Online image and inventory image titles.

Existing values and old text entries in `config.yml` are retained while missing settings are added. Language migration runs before main configuration completion, including for legacy files without `config-version`. After a successful migration, `zh_CN.yml` receives this internal marker to prevent subsequent reloads from overwriting the language file:

```yaml
_migration:
  legacy-config-v1: true
```

After reviewing the language file, you can remove obsolete `messages`, `message`, `aliases`, `usage`, and image `title` entries from the old configuration. Edit the language file directly afterward. To deliberately import the old configuration again, remove the marker and run `/shitbot reload`.

## OneBot connection

```yaml
onebot:
  enabled: true
  websocket-url: "ws://127.0.0.1:3001"
  access-token: ""
  allow-insecure-remote-websocket: false
  allow-all-groups: false
  allowed-group-ids:
    - 123456789
```

| Setting | Meaning |
| --- | --- |
| `enabled` | Whether to connect to OneBot |
| `websocket-url` | OneBot v11 forward WebSocket address |
| `access-token` | If nonempty, authenticate with `Authorization: Bearer <token>` |
| `allow-insecure-remote-websocket` | Allow plaintext `ws://` on non-loopback addresses; rejected by default |
| `allow-all-groups` | Accept messages from any group |
| `allowed-group-ids` | Allowed groups and the destinations for game-to-QQ forwarding |

Connection, action, heartbeat, and reconnection settings normally work with their defaults. For high latency, consider increasing `connect-timeout-seconds`, `action-timeout-seconds`, and `heartbeat-timeout-seconds`.

## Group notices

Notices are configured under `onebot.notices`.

### Startup notices

```yaml
onebot:
  notices:
    server-startup:
      enabled: true
      target-server: ""
      check-interval-seconds: 5
```

- Spigot standalone and Nukkit-MOT: leave `target-server` empty to notify after this instance starts and connects to a bot adapter.
- BungeeCord/Velocity: an empty value announces proxy startup. A backend name from the proxy configuration makes the proxy wait until that backend first becomes reachable.
- Notices go to all `onebot.allowed-group-ids`, plus `qq-official.allowed-group-openids` when `qq-official.allow-proactive-messages` is enabled.

See [Server startup notices](startup-notices.md) for examples, status ping semantics, and pending notices across reloads.

### Group welcomes and unbinding on leave

```yaml
onebot:
  notices:
    group-join-welcome:
      enabled: true
    group-leave-unbind:
      enabled: false
```

`group-leave-unbind` deletes a member's QQ bindings when they leave an allowed group. Enable this destructive rule only if it matches your server policy. Startup and welcome text is under `notices` in the selected language file.

## Built-in QQ commands

`onebot.commands` controls three built-in features:

```yaml
onebot:
  commands:
    bind:
      enabled: true
    online-image:
      enabled: true
    inventory:
      enabled: true
```

Switches are in `config.yml`; aliases and usage are under `commands` in the language file. Aliases must match the group message. TPS and other shortcut switches, permissions, and execution behavior are in `commands.yml`, with display text under the language file's `console` section.

## Chat forwarding

```yaml
forwarding:
  game-to-group:
    enabled: true
    require-prefix: true
    prefix: "#qq "
  group-to-game:
    enabled: true
    require-prefix: true
    prefix: "#mc "
    media-mode: "browser"
```

- `enabled` controls each direction separately.
- `require-prefix: true` forwards only messages with the configured prefix.
- `require-prefix: false` forwards all nonempty messages.
- The trailing space in `prefix` is part of the prefix. An empty prefix matches all nonempty messages.
- Game messages go to every group in `onebot.allowed-group-ids`, plus `qq-official.allowed-group-openids` when `qq-official.allow-proactive-messages` is enabled.

`media-mode` options:

| Value | Behavior |
| --- | --- |
| `browser` | Java clients show clickable media labels that open a browser; Nukkit-MOT shows labels and raw URLs |
| `picturebridge` | Adds PictureBridge markers for images and emoji on Java clients; players without the mod can still use web links |

`picturebridge` requires the [PictureBridge](https://github.com/hutuyee/PictureBridge) client mod. Nukkit-MOT does not use this protocol.

## Account binding

```yaml
binding:
  enabled: true
  allow-multiple-ids-per-qq: true
  maximum-ids-per-qq: 5
  code-length: 6
  expire-minutes: 10
```

- An unbound player joining a server protected by binding receives a one-time code.
- With `en_US`, send `bind <Minecraft ID> <code>` in QQ; with `zh_CN`, use `绑定 <游戏ID> <验证码>`.
- Minecraft IDs match exactly, including case.
- `allow-multiple-ids-per-qq: false` allows only one Minecraft ID per QQ account.
- `maximum-ids-per-qq` applies to both normal binding and EasyBot imports.

Code attempt limits, cooldowns, and the alphabet have secure defaults and normally need no changes.

## Database

```yaml
database:
  type: "sqlite"
  sqlite:
    file: "shitbot.db"
```

SQLite is suitable for one instance. A proxy with multiple backends must use MySQL, with every instance connected to the same database. See [Databases and migration](database.md).

## Online status images

`image` controls online status image settings such as server name, font, width, players per row, maximum players, and avatar service. Translated titles are managed in the language files.

Common settings:

```yaml
image:
  renderer: "java"
  template: "default"
  server-name: "Server-Status"
  font-name: "Microsoft YaHei"
  players-per-row: 5
  maximum-players: 200
  avatar:
    enabled: true
    url-template: "https://mc-heads.net/avatar/%player%/64"
```

On Linux, install the font named by `font-name` to avoid missing or substituted Chinese glyphs. For Bedrock players on Nukkit-MOT, you can use an avatar service that supports Xbox IDs.

### Lightweight theme files

The generated `templates/default.yml` contains both `online` and `inventory` themes. To maintain multiple appearances, copy it to a named file such as `templates/ocean.yml`, then select the name without `.yml`:

```yaml
image:
  template: "ocean"

inventory:
  template: "ocean"
```

`image.template` and `inventory.template` can select different files. Names may contain only letters, digits, underscores, and hyphens. You can initially write only the fields you want to override; startup or reload copies the remaining fields from `templates/default.yml` and saves them. Values already present in the custom file are retained.

## Personal profiles

Group members can send `profile` or `personal profile`, optionally followed by one of their own bound Minecraft IDs. The built-in card is controlled by `profile`:

```yaml
profile:
  skin-url-template: "https://mc-heads.net/body/%player%/180"
  permission-group-placeholder: "%luckperms_primary_group_name%"
  points-placeholder: "%playerpoints_points%"
  target-server: ""
  output-file: "profile.png"
```

Permission group and points use PlaceholderAPI (proxies forward through `target-server`). Missing plugins, offline players, empty values, and resolution failures hide the field without failing the image. ShitBot stores accumulated online time in `shitbot_player_stats`; external templates can read it through the `player-profile` provider.

Advanced templates include an editable profile card under `image-templates/player-profile/`. Enable `image-templates.commands.player-profile.enabled` in `commands.yml` to query a bound character with `custom profile`; see [Profile and inventory templates](image-templates.md#profile-and-inventory-templates) for setup.

Themes control layout dimensions, font sizes, corner radii, strokes, background gradients, cards, text, status colors, slots, and placeholder avatars. Supported colors:

- `#RRGGBB`: opaque.
- `#AARRGGBB`: alpha first, with `AA` controlling opacity.

Translated text and time formats remain under `image` and `inventory` in `lang/*.yml`. Runtime settings such as width, fonts, avatar requests, caches, and output files remain in `config.yml`. Numeric theme values are bounded. Apply changes with `/shitbot reload`.

### Advanced scene templates

The advanced system is separate from the lightweight `templates/*.yml` themes. It is disabled by default and does not download its component:

```yaml
image:
  # java uses the built-in image; custom uses a published advanced template.
  renderer: "java"
  custom-template: "online-status"

custom-image-templates:
  enabled: false
  directory: "image-templates"
  remote-images:
    enabled: true
```

ShitBot loads the matching `ShitBotRenderer` only when `custom-image-templates.enabled: true`. Normal mode checks the cache and downloads the component, checksum, and signature when needed. With `debug: true`, it uses only the local JAR in the matching version directory. With `image.renderer: "java"`, the built-in online image remains active while the advanced editor, custom QQ commands, and plugin API can be used separately. With `custom`, `server status` (`服务器状态` in Chinese) and `/shitbot image` use the published template selected by `image.custom-template`.

HTTPS remote images are enabled by default, and the default online template gets player avatars through `image.avatar.url-template`. This setting does not load the component while the main advanced-template switch is off. An explicit `remote-images.enabled: false` in an older configuration is preserved; set it to `true` and reload if you want avatars.

See [Image rendering and advanced templates](image-templates.md) for component settings, scene YAML, providers, the editor, and the API.

## Inventory queries

`inventory` controls the theme, snapshot interval, offline retention, rendering concurrency, and texture sources. Networks need backends to save snapshots and the proxy to read them through shared MySQL.

See [Inventory queries and textures](inventory.md) for resource packs, client JARs, mod items, and custom icons.

## Custom text

The selected `lang/*.yml` controls replies, kick messages, image text, media labels, admin feedback, and console request results. Common placeholders:

| Placeholder | Meaning |
| --- | --- |
| `%player%` | Minecraft ID |
| `%code%` | Binding verification code |
| `%qq%` | QQ ID |
| `%expire_minutes%` | Code lifetime |
| `%maximum_ids%` | Maximum bound IDs per QQ |
| `%at%` / `%艾特%` | Mention the sender in a QQ reply |

Use `|` for YAML multiline messages and keep indentation consistent. Do not delete or translate keys; edit only their values.

## commands.yml

`commands.yml` contains:

- The global QQ shortcut switch and cooldown.
- TPS settings, permissions, and target.
- Custom shortcuts, permissions, execution locations, and commands.
- Advanced image aliases, bound-player selection, backend targets, permissions, and separate cooldowns.
- The authenticated BungeeCord/Velocity-to-Spigot channel.

Built-in TPS and `luckperms-editor` aliases and replies are in the language file. For a new shortcut, you can put fallback `aliases`, `message`, and `failed` fields in `commands.yml`, or define them under `console.shortcuts.<name>` in the language file. See [Commands and permissions](commands.md) and [Proxies and backend servers](proxy-backend.md).

## allowshitbot

Only the current group owner can send `allowshitbot` or `/allowshitbot` to save and activate this group's allowlist entry. Official bots check the message sender's `author.member_role=owner` and normally require mentioning the bot; OneBot checks `sender.role=owner`. Administrators, ordinary members, missing or unknown roles, and direct messages cannot enroll groups. Enrollment grants no game commands. See [group enrollment](qq-official.md).
