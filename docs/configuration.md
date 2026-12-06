# 配置说明

**简体中文** | [English](en/configuration.md)

ShitBot 首次启动会在插件数据目录生成：

- `config.yml`：语言选择、更新、OneBot、转发、绑定、数据库、图片和背包配置；
- `commands.yml`：TPS、QQ 快捷命令、高级图片模板群命令和代理—后端命令通道；
- `lang/zh_CN.yml` 与 `lang/en_US.yml`：所有主要用户文本、内置指令别名和图片文字；
- `templates/default.yml`：在线列表与背包图片的默认布局和配色。

配置文件都有默认注释。修改后执行 `/shitbot reload`；如果调整了插件 JAR、Java、TLS 证书或服务端核心，请正常重启实例。

每次启动和 `/shitbot reload` 都会按当前版本的内置文件补全 `config.yml`、`commands.yml`、两个内置语言文件和默认图片主题，并把结果写回磁盘。整个文件被删除、文件为空、缺少键，或值写成 `key:` / `key: null` 时都会补齐。已有配置值、自定义键和 YAML 注释会保留；显式的 `false`、`0`、`""` 和 `[]` 不视为缺失，列表也不会按位置混入默认元素。内容完整时不重写文件；YAML 语法错误会报错并保留原文件。

当前选用的自定义语言文件会从数据目录的 `lang/zh_CN.yml` 补齐，当前选用的图片主题会从 `templates/default.yml` 补齐；文件不存在时也会生成。补齐后的字段会成为该文件中可直接编辑的配置。高级图片模板的默认草稿恢复规则见[图片模板](image-templates.md#模板目录)。

官方凭证、`bot.platform`（`onebot` / `qq-official` / `both`）、`bot.priority` / `bot.coordination` 双平台优先级与分工、`binding.login-platform` 与玩家覆盖规则，见[官方机器人与双平台绑定](qq-official.md)。原有 `onebot.commands` 开关由两个适配器共用。

## 自动配置备份

Spigot、BungeeCord、Velocity 和 Nukkit 都会自动将旧配置保存在插件数据目录的 `config-backups/`，无需开启额外配置：

- 插件版本发生变化时，在首次加载、补全或迁移配置之前，备份已有的 `config.yml`、`commands.yml`，以及 `lang/`、`templates/` 中的所有 `.yml` / `.yaml` 文件，包括自定义语言和主题。首次使用此功能且已有配置时，也会先备份。
- `/shitbot update` 在新 JAR 校验通过之后、替换当前 JAR 之前，备份同一组配置。代理联动更新中的每个后端也会独立备份；新版本启动时仍会保存启动前的配置，保留更新命令执行后可能发生的修改。
- 自动补齐缺失键、填充 `null`、修复空文件或迁移旧版语言文本时，每次覆盖已有文件之前都会再备份该文件，即使插件版本没有变化。

每份备份使用 `<时间>-<原因>-<唯一编号>/` 目录，并保留文件的原始内容、注释和相对路径。例如，整组备份中的主配置仍是 `<备份目录>/config.yml`，语言文件仍是 `<备份目录>/lang/zh_CN.yml`。日志会输出备份的完整目录；后续备份不会覆盖或自动清理历史备份，管理员可以直接与当前文件对比，再按需替换。

首次安装或恢复已删除文件时，没有旧内容的文件不会生成空备份。同版本下正常启动或重载，如果配置完整且不需要迁移，也不会反复生成备份。`config-backups/last-version.txt` 用于识别版本变化，手动清理旧备份目录时应保留它。

备份失败会停止对应配置写入或 JAR 替换，并记录错误。以 `.pending-` 开头的目录表示未完成的备份，不应当作完整快照恢复。需要恢复时，先停止服务器或代理，再将选定备份中的配置文件按原相对路径复制回插件数据目录；重新启动时仍会按当前版本执行配置补全。

自动备份范围限于上述配置文件；数据库、高级模板目录 `image-templates/` 和自定义图片资源仍按[升级说明](updating.md)手动备份。

## 语言文件

`config.yml` 顶层使用不带扩展名的语言名：

```yaml
language: "zh_CN"
```

切换英文时改为 `en_US`。扩展其他语言时，复制 `lang/zh_CN.yml` 或 `lang/en_US.yml`，例如改名为 `zh_TW.yml`，完整翻译后设置 `language: "zh_TW"`。语言名只允许字母、数字、下划线和连字符。

内置 `zh_CN.yml` 和 `en_US.yml` 会各自从插件内对应的语言文件补齐缺失文本。自定义语言缺少的键会从数据目录的 `zh_CN.yml` 补齐并保存，后续可直接翻译新增字段。必须保留 `%player%`、`%result%` 等占位符。Minecraft 文本支持 `&` 颜色代码。

## 更新提示与自动更新

在 `config.yml` 中配置：

```yaml
update:
  notify: true
  auto-update: false
```

- `update.notify`：是否在控制台和有 `shitbot.admin` 权限的管理员上线时提示发现新版本，默认 `true`。关闭后不会显示缓存中的版本提醒；手动更新回复和实际自动更新的结果、错误日志仍会保留。
- `update.auto-update`：启动或 `/shitbot reload` 成功后，检查到可用新版本时是否自动下载更新，默认 `false`。自动更新沿用手动更新的 SHA-256、签名、JAR 校验和备份流程，完成后仍需正常重启生效。

两个开关彼此独立，可以关闭提示并开启自动更新。两项都为 `false` 时，不会在启动或 reload 后自动检查 Release，仍可手动执行 `/shitbot update`。检查在后台执行，每次启动或成功 reload 触发一次，不定时轮询。

BungeeCord 开启自动更新时，会沿用 `/shitbot update` 的流程，同时更新代理并联动 `backend-transport.endpoints` 中配置的 Spigot 后端。后端模式的 Spigot 继续由代理负责通知和分发，不独立检查 GitHub；后端本地的自动更新开关不阻止代理下发的更新请求。安装方式和旧版 JAR 清理规则见[升级与自动更新](updating.md)。

## 调试模式

本地测试时可以在 `config.yml` 顶层开启：

```yaml
debug: true
```

开启后会输出 OneBot token 是否已配置、发送给 QQ 的请求 JSON 和 QQ 返回的原始 JSON；日志会隐藏已配置的 token，连接日志不输出 URL 路径、用户信息或查询参数。QQ 官方适配器使用同一开关，以 `[debug] [QQ official]` 输出网关收发 JSON、HTTP 请求/响应与状态码、token 刷新状态、消息过滤原因和重连过程；ClientSecret、AccessToken、会话 ID、媒体凭据和上传地址会隐藏，图片 Base64 不会写入日志，过长的内容会截断。修改开关后执行 `/shitbot reload` 或重启服务生效。

启用高级图片模板时，只加载插件数据目录下的 `components/image-renderer/<版本>/ShitBotRenderer-<版本>.jar`，不会下载渲染组件。`<版本>` 取自 `custom-image-templates.component.version`，留空时使用当前平台插件版本。

本地 JAR 仍会检查大小、组件服务入口和内嵌版本，但会跳过 SHA-256、`.sig` 和公钥校验；本地 JAR 缺失或无效时直接报错，不会回退到 Release 下载。调试结束后请关闭此选项，因为消息内容仍可能包含绑定验证码等敏感信息。

### 从旧配置迁移文本

加载 `config-version: 1` 的旧 `config.yml` 时，ShitBot 会自动把以下内容写入数据目录中的 `lang/zh_CN.yml`：

- `messages` 下的全部旧回复和踢出文本；
- 入群欢迎与服务器启动通知文本；
- 绑定、在线图片和背包指令的别名与用法；
- 在线图片标题与背包图片标题。

旧 `config.yml` 的已有值和旧文本项会保留，只补齐缺失配置。语言迁移在补全主配置前执行，因此缺少 `config-version` 的旧文件也能迁移。迁移成功后，`zh_CN.yml` 会增加以下内部标记，避免每次 reload 都用旧配置覆盖语言文件：

```yaml
_migration:
  legacy-config-v1: true
```

确认语言文件内容正确后，可以自行删除旧配置中已经废弃的 `messages`、`message`、`aliases`、`usage` 和图片 `title`。此后请直接修改语言文件；如果确实需要重新导入旧配置，先删除上述迁移标记，再执行 `/shitbot reload`。

## OneBot 连接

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

| 配置 | 说明 |
| --- | --- |
| `enabled` | 是否连接 OneBot |
| `websocket-url` | OneBot v11 正向 WebSocket 地址 |
| `access-token` | 非空时使用 `Authorization: Bearer <token>` 鉴权 |
| `allow-insecure-remote-websocket` | 是否允许非回环地址使用明文 `ws://`；默认拒绝 |
| `allow-all-groups` | 是否接受任意群的消息 |
| `allowed-group-ids` | 允许处理的群号，也是游戏消息转发到 QQ 的目标群 |

连接、Action、心跳和重连参数通常保持默认即可。网络延迟较大时，可以适当增加 `connect-timeout-seconds`、`action-timeout-seconds` 和 `heartbeat-timeout-seconds`。

## 群通知

通知位于 `onebot.notices`。

### 启动通知

```yaml
onebot:
  notices:
    server-startup:
      enabled: true
      target-server: ""
      check-interval-seconds: 5
```

- Spigot standalone 和 Nukkit-MOT：`target-server` 保持为空，在本实例启动并连接机器人后通知。
- BungeeCord/Velocity：留空时通知代理启动；填写代理配置中的子服名时，代理会持续检查该子服，首次可连接后通知。
- 通知发送到全部 `onebot.allowed-group-ids`，以及开启 `qq-official.allow-proactive-messages` 时的 `qq-official.allowed-group-openids`。

具体配置示例、状态 ping 的含义和重载时的补发规则见[服务器启动提醒](startup-notices.md)。

### 入群欢迎与退群解绑

```yaml
onebot:
  notices:
    group-join-welcome:
      enabled: true
    group-leave-unbind:
      enabled: false
```

`group-leave-unbind` 会在成员退出允许群时删除其 QQ 绑定，属于破坏性业务规则，确认符合服务器规则后再开启。
启动通知和欢迎文本位于所选语言文件的 `notices` 下。

## QQ 内置指令

`onebot.commands` 控制三个内置功能：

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

开关在 `config.yml` 中；别名和用法文本位于语言文件的 `commands` 下。别名必须与群消息中的文本匹配。TPS 和其他快捷命令的开关、权限及执行行为在 `commands.yml` 中配置，显示文本在语言文件的 `console` 下配置。

## 群服互通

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

- `enabled` 分别控制两个转发方向。
- `require-prefix: true` 时，只转发带指定前缀的消息。
- `require-prefix: false` 时，转发所有非空消息。
- `prefix` 末尾空格属于前缀的一部分；设为空字符串时会转发全部非空消息。
- 游戏消息会发送到 `onebot.allowed-group-ids`，以及开启 `qq-official.allow-proactive-messages` 时的 `qq-official.allowed-group-openids`。

`media-mode` 可选：

| 值 | 行为 |
| --- | --- |
| `browser` | Java 客户端显示可点击的媒体标签，在浏览器打开；Nukkit-MOT 显示标签和原始 URL |
| `picturebridge` | 为 Java 客户端的图片和表情添加 PictureBridge 标记；未安装模组的玩家仍可使用网页链接 |

`picturebridge` 需要玩家客户端安装 [PictureBridge](https://github.com/hutuyee/PictureBridge)。Nukkit-MOT 不使用该协议。

## 账号绑定

```yaml
binding:
  enabled: true
  allow-multiple-ids-per-qq: true
  maximum-ids-per-qq: 5
  code-length: 6
  expire-minutes: 10
```

- 未绑定玩家进入受绑定保护的服务端时，会收到一次性验证码。
- 玩家在 QQ 群发送 `绑定 <游戏ID> <验证码>` 完成绑定。
- 游戏 ID 大小写精确匹配。
- `allow-multiple-ids-per-qq: false` 时，每个 QQ 只能绑定一个游戏 ID。
- `maximum-ids-per-qq` 同时约束普通绑定与 EasyBot 数据迁移。

验证码尝试次数、冷却时间和字符集已有安全默认值，通常不需要修改。

## 数据库

```yaml
database:
  type: "sqlite"
  sqlite:
    file: "shitbot.db"
```

单实例可以使用 SQLite。代理与多个后端必须使用 MySQL，且全部实例连接同一个数据库。完整配置和迁移流程见[数据库与数据迁移](database.md)。

## 在线状态图片

`image` 控制在线人数图片的标题、服务器名、字体、宽度、每行玩家数、最大玩家数和头像服务。

常用项：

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

Linux 环境中必须安装 `font-name` 指定的字体，否则中文可能回退或显示异常。Nukkit-MOT 有 Bedrock 玩家时，可将头像地址替换为支持 Xbox ID 的服务。

### 轻量主题文件

首次启动生成的 `templates/default.yml` 同时包含 `online` 和 `inventory` 两段主题。不要直接依赖修改默认文件来区分多套外观；复制它并改名，例如 `templates/ocean.yml`，然后在 `config.yml` 中选择不带 `.yml` 的名称：

```yaml
image:
  template: "ocean"

inventory:
  template: "ocean"
```

`image.template` 选择在线列表使用的文件，`inventory.template` 选择背包图片使用的文件，两者可以不同。模板名只允许字母、数字、下划线和连字符。自定义文件可以先只写需要覆盖的字段，启动或重载时会从 `templates/default.yml` 补齐其余字段并保存；已经写入的值会保留。

## 个人资料

QQ 群发送 `个人资料` 或 `个人信息` 可生成内置个人资料图，也可以追加自己绑定的游戏 ID。`profile` 配置控制皮肤地址和可选字段：

```yaml
profile:
  skin-url-template: "https://mc-heads.net/body/%player%/180"
  permission-group-placeholder: "%luckperms_primary_group_name%"
  points-placeholder: "%playerpoints_points%"
  target-server: ""
  output-file: "profile.png"
```

权限组和点券由 PlaceholderAPI（代理通过 `target-server` 转发到后端）解析；插件缺失、玩家离线、变量为空或解析失败时会隐藏该项，不影响图片生成。累计在线时长写入 `shitbot_player_stats`，外置模板可通过 `player-profile` 数据提供器读取。

高级模板还自带可在编辑器中修改的 `image-templates/player-profile/` 个人信息卡片。开启 `image-templates.commands.player-profile.enabled` 群命令入口后，可用 `自定义个人信息` 查询绑定角色；启用步骤见[个人信息与背包模板](image-templates.md#个人信息与背包模板)。

模板可调整主要布局尺寸、各类字号、圆角、描边、背景渐变、卡片、文字、状态、槽位和占位头像颜色。颜色支持以下格式：

- `#RRGGBB`：不透明颜色；
- `#AARRGGBB`：带透明度，前两位 `AA` 是透明度。

图片中的可翻译文字和时间格式仍在 `lang/*.yml` 的 `image`、`inventory` 下管理；图片宽度、字体名称、头像请求、缓存和输出文件等运行参数仍在 `config.yml`。模板数值会限制在安全范围内，修改后执行 `/shitbot reload` 生效。

### 高级场景模板

高级系统与上述 `templates/*.yml` 轻量主题互相独立。默认关闭，也不会下载渲染组件：

```yaml
image:
  # java 使用内置在线图；custom 让内置在线图改用已发布的高级模板。
  renderer: "java"
  custom-template: "online-status"

custom-image-templates:
  enabled: false
  directory: "image-templates"
  remote-images:
    enabled: true
```

只有 `custom-image-templates.enabled: true` 时，插件才加载同版本 `ShitBotRenderer`。正常模式会检查本地缓存并按需下载组件、checksum 和签名；`debug: true` 时只使用对应版本目录里的本地 JAR，不会下载。保持 `image.renderer: "java"` 时，默认在线图仍走内置路径，但高级编辑器、自定义群命令和插件 API 可以单独使用；设为 `custom` 时，`服务器状态` 和 `/shitbot image` 读取 `image.custom-template` 指定的发布版本。

高级模板的 HTTPS 远程图片默认开启，默认在线模板会使用 `image.avatar.url-template` 获取玩家头像。总开关关闭时不会因这一设置加载高级组件。旧配置中显式设置的 `remote-images.enabled: false` 会保留，需要头像时改为 `true` 后重载。

完整组件配置、场景 YAML、数据提供器、编辑器和 API 见[图片渲染与高级模板](image-templates.md)。

## 背包查询

`inventory` 控制图片模板、快照间隔、离线保留时间、渲染并发和材质来源。群组服需要让后端保存快照，并让代理通过共享 MySQL 读取快照。

材质包、客户端 JAR、Mod 物品和自定义图标的配置见[背包查询与材质配置](inventory.md)。

## 自定义文本

所选 `lang/*.yml` 中可以修改回复、踢出信息、图片文字、富媒体标签、管理员命令反馈和控制台请求结果。常用变量：

| 变量 | 含义 |
| --- | --- |
| `%player%` | 游戏 ID |
| `%code%` | 绑定验证码 |
| `%qq%` | QQ 号 |
| `%expire_minutes%` | 验证码有效时间 |
| `%maximum_ids%` | 单个 QQ 最大绑定数 |
| `%at%` / `%艾特%` | 在 QQ 回复中艾特发送者 |

YAML 多行消息应使用 `|`，并保持后续行缩进一致。不要删除或翻译键名，只修改冒号右侧的值。

## commands.yml

`commands.yml` 包含：

- QQ 快捷命令总开关和冷却；
- TPS 指令的开关、权限和目标；
- 自定义快捷命令、权限、执行位置和执行内容；
- 高级图片模板的群聊别名、绑定玩家来源、目标子服、权限和独立冷却；
- BungeeCord/Velocity 到 Spigot 后端的认证通道。

内置 TPS 与 `luckperms-editor` 的别名和回复模板位于语言文件；新增自定义快捷命令时，可以暂时在 `commands.yml` 中填写 `aliases`、`message` 和 `failed`，也可以在语言文件的 `console.shortcuts.<名称>` 下提供同名文本。命令配置见[命令与权限](commands.md)，代理通道见[代理与后端子服](proxy-backend.md)。

## allowshitbot 群登记

仅本群群主可发送 `allowshitbot`（或 `/allowshitbot`）将当前群加入白名单。官方机器人检查本条消息发送者的 `author.member_role=owner`，默认需 @机器人；OneBot 检查 `sender.role=owner`。管理员、普通成员、缺失或未知角色以及私聊均不能登记。成功保存后立即生效；这条权限不授予游戏指令。详见[群内登记白名单](qq-official.md#在群内登记白名单)。
