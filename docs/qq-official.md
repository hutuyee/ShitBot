# QQ 官方机器人与双平台绑定

[English](en/qq-official.md)

ShitBot 可直接连接 QQ 官方 OpenAPI v2，也可继续连接提供真实 QQ 号的 OneBot v11 实现。四个平台共用同一套接入、数据库和登录规则，无需另装一个机器人插件。

## 选择运行平台

默认只运行 OneBot，旧配置和数字 QQ 绑定继续有效：

```yaml
bot:
  platform: "onebot"
```

`bot.platform` 可选 `onebot`、`qq-official`、`both`。选择 `both` 才会同时连接两个平台。`onebot.enabled` 只控制 OneBot，不会关闭官方适配器。

仅运行官方机器人时：

```yaml
bot:
  platform: "qq-official"

qq-official:
  app-id: "你的AppID"
  client-secret: "你的AppSecret"
  sandbox: false
  allow-all-groups: false
  allowed-group-openids:
    - "事件中的群OpenID"
  direct-messages: false
  receive-all-group-messages: false
  allow-proactive-messages: false
```

AppID 应是开放平台提供的数字字符串。不要填写机器人 QQ 号，也不要把 AccessToken 或 Bot Token 当成 ClientSecret。AccessToken 由插件获取并缓存，接近到期时按需刷新；明确的鉴权拒绝最多刷新重试一次。

## 在开放平台准备应用

1. 创建机器人应用，取得 AppID 与 ClientSecret，并配置实际使用的群聊、单聊和消息接口权限。
2. 按开放平台要求配置正式发布状态，并把机器人添加到目标 QQ 群并取得 WebSocket 能力
3. 填写凭证并重载。由当前群主发送 `@机器人 allowshitbot`（或 `@机器人 /allowshitbot`）。将本群加入白名单、保存并立即生效。机器人已在群内也可直接使用。
4. 在已授权群里 @机器人发送 `服务器状态`，检查连接和图片回复；再用游戏登录提示中的验证码执行 `绑定 H_aaa 验证码`。

空允许列表并且 `allow-all-groups: false` 时，只让精确的 `allowshitbot` / `/allowshitbot` 登记请求进入群主身份检查，其他群消息仍被过滤；收到请求不等于已授予群访问权限。`allow-all-groups: true` 只放开接收范围；游戏转发和开服通知仍只发送到显式列出的群，避免向偶然发现的群推送消息。

## 在群内登记白名单

群主在当前群发送 `@机器人 allowshitbot` 或 `@机器人 /allowshitbot` 即可登记，只检查本条消息发送者的 `author.member_role` 是否为 `owner`。OneBot 对应检查 `sender.role=owner`。

成功后将当前官方群写入 `config.yml` 的 `qq-official.allowed-group-openids`，OneBot 写入 `onebot.allowed-group-ids`。仅登记当前平台和当前群，不接受其他群参数。保存成功后立即更新接收范围和显式转发/通知目标，重复登记不改写配置；保存失败不放行。此权限不授予游戏指令。

旧配置中的 `group-allowlist.administrators`、`group-allowlist.allow-reported-group-admins` 以及旧 `qq-official-group-inviters.yml` 文件均不再读取，可删除；已保存的群白名单继续有效。移除群白名单条目并 reload 可撤销群访问。

### 登记消息曾被记成 Ignored 时

兼容当前机器人自身的 `<@id>` / `<@!id>` 前缀以及 `/allowshitbot`。已下发的 `GROUP_MESSAGE_CREATE` 中，精确的登记请求也能进入群主身份检查；明确 @当前机器人的消息也可处理，其他全量消息仍受原开关限制。官方群聊、全量群消息和单聊的发送者标识均只读取 `author.id`；缺失或无效时忽略消息，不回退 `member_openid` 或 `user_openid`。身份不会按昵称合并。

无需打开 `allow-all-groups`。若消息未提供 `author.member_role=owner`，插件会拒绝并在控制台显示本条消息的发送者角色，请由群主重新发送。

## 双平台优先级与分工（`both` 模式）

当 `bot.platform` 设为 `both` 时，可通过 `bot.priority` 与 `bot.coordination` 决定同一事件由哪个平台负责，避免消息重复转发或刷屏：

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

- `bot.priority`：平台优先级列表（可选 `onebot`、`qq-official`），默认先 `onebot` 后 `qq-official`。只写一个平台时会自动补全另一个作为兜底。
- `game-to-group` / `group-to-game` / `server-startup`：支持 `priority`（默认，仅最高优先级且当前在线、已配置对应目标群的平台发送/接收，断开时自动切换）、`onebot`（固定仅 OneBot）、`qq-official`（固定仅官方机器人）或 `both`（两个平台都执行，适合分群部署）。
- `commands`：控制查询与控制台命令（`服务器状态`、`背包`、`个人资料`、`tps`、快捷命令与图片模板），可选 `both`（默认）、`priority`、`onebot`、`qq-official`。OneBot 不会再剥离消息开头对其他用户的 `@提及`（例如 `@官方机器人 服务器状态` 只会触发官方机器人）；若同群同时启用了 `qq-official.receive-all-group-messages`，建议按需要设为 `priority`。
  - `priority` 且开启 `receive-all-group-messages` 时，依赖绑定的命令（`背包`、`个人资料`、需要绑定的 `tps`/快捷命令/图片模板）会按绑定回退：高优先级平台查到发送者已绑定则直接回复；未绑定时会等待低优先级平台（最多约 3 秒）——低优先级平台查到绑定就由它回复，两边都未绑定才由高优先级平台回复"未绑定"。两个平台没有共同的群/用户标识，因此按相同命令文本在该时间窗口内配对。
- `bind`：控制账号绑定（`allowshitbot` 群白名单登记始终按各自平台独立生效）：
  - `silent-secondary`（默认）：由最高优先级在线平台正常绑定并回复结果；当较低优先级平台也收到同一条（或 15 秒内同验证码的）绑定请求时，会自动静默完成另一平台的数据库绑定且**不再重复发送回复**。若主平台断线，备选平台会自动转为回复方。
  - `priority`：仅最高优先级在线平台受理绑定并回复。
  - `onebot` / `qq-official`：固定只由指定平台处理绑定。
  - `both`：两个平台都会执行绑定并各自发送回复（同样支持同一验证码 15 秒跨平台生效）。

## 登录绑定规则

运行平台与登录规则分别配置。未满足条件时，登录提示会说明需要绑定的平台；自定义踢出文本可使用 `%binding_platform%` 占位符。`binding.login-platform` 支持：

| 值 | 允许登录的绑定 |
| --- | --- |
| `active`（默认） | 跟随 `bot.platform`；只启用一个平台时要求该平台，`both` 时任一种即可 |
| `qq-official` | 必须有官方机器人绑定，单独的 QQ 号绑定不够 |
| `onebot` | 必须有真实 QQ 号绑定，单独的官方绑定不够 |
| `either` | 有上述任意一种绑定即可；无需同时绑定 |

例如，同时运行两个机器人，要求 `H_aaa` 绑定官方机器人、`OtherPlayer` 绑定 QQ 号，其余玩家任意一种即可：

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

玩家名大小写精确匹配；`H_aaa` 与 `h_AAA` 的规则和绑定互不共用。`binding.enabled: false` 仍会关闭绑定登录校验。

管理员通过 `/shitbot whitelist add - H_aaa` 显式添加的无账号白名单是人工放行，始终允许该玩家登录，但不会授予任何 QQ 账号查询或执行命令的权限。要严格要求账号绑定，应删除相应人工白名单。

## 同一玩家添加第二个平台的绑定

每个玩家可保存一份 OneBot 绑定和一份官方绑定，两份记录互不覆盖。首次未满足登录规则时，登录提示会提供验证码。已经能进服、还要追加另一种绑定时，由管理员执行：

```text
/shitbot whitelist code H_aaa
```

将返回的验证码私下交给该玩家，让玩家在另一个机器人上发送 `绑定 H_aaa 验证码`。验证码仍是有期限、有错误次数限制的一次性凭证；成功绑定一个平台后即被消费，添加另一平台需再取一次。

管理命令需要 `shitbot.admin`，四个平台均支持：

| 命令 | 行为 |
| --- | --- |
| `/shitbot whitelist get H_aaa` | 查看该玩家的两种绑定及所属平台 |
| `/shitbot whitelist code H_aaa` | 签发或取回当前有效验证码，不删除已有绑定 |
| `/shitbot whitelist remove H_aaa` | 删除该玩家的全部平台绑定并请求断开连接 |
| `/shitbot whitelist qq 123456789` | 查询真实 QQ 的角色 |
| `/shitbot whitelist qq qqbot:AppID:g:群OpenID:用户ID` | 查询指定官方身份的角色；实际填写真实 AppID/OpenID |
| `/shitbot whitelist remove-qq 账号标识` | 只移除该账号的绑定，另一平台继续保留 |

移除一种账号后，只有不再满足登录规则的玩家会被断开。例如 `either` 下仍有官方绑定的玩家，不会因为 OneBot 退群解绑被踢出。

## 官方身份与 QQ 号的区别

官方机器人拿到的是 OpenID，不能从中推算真实 QQ 号，也不能按昵称自动合并身份。数据库中使用明确的命名空间：

| 场景            | 账号标识 |
|---------------| --- |
| OneBot        | 原始数字 QQ 号，例如 `123456789` |
| 官方群聊          | `qqbot:AppID:g:group_openid:id` |
| 官方单聊（没写 可以不管） | `qqbot:AppID:c:id` |

上表中的用户 `id` 只来自事件发送者的 `author.id`，群聊和单聊均不读取 `member_openid`、`user_openid`。顶层 `id` 仍是消息 ID，用于被动回复；它与用户 ID 分开保存。

升级前若旧绑定使用的 OpenID 值与 `author.id` 不同，需要由管理员明确移除旧的官方身份绑定，再签发验证码重新绑定；不会按昵称或两个不同 ID 自动迁移绑定。

不同 AppID、群上下文和单聊上下文按独立身份处理。当前每个玩家最多保留一个官方身份；在哪个官方会话绑定，就在哪个身份下查询自己的角色。更换应用或绑定会话时，先明确移除旧的官方账号绑定，再用新验证码重新绑定。已有 QQ 号绑定不会自动变成官方绑定。

`onebot.commands`、语言文件的命令别名和回复、`commands.yml` 的 TPS/快捷命令以及图片功能由两个适配器共用。使用官方斜杠指令菜单或发送带单个前导 `/` 的命令（如 `/服务器状态`、`/绑定`、`/背包`、`/个人资料`、`/tps`）时会自动匹配现有别名，无需重复配置；聊天转发前缀（如 `/mc `）和原有显式 `/` 别名不受影响。背包、个人资料和需要绑定的快捷命令只查询消息发送者在当前平台身份下拥有的角色，不会继承另一种账号的权限。

## 群服互通、图片与通知

默认接收 `GROUP_AT_MESSAGE_CREATE`，需要 @机器人。只有应用获得全量群消息能力并开启 `qq-official.receive-all-group-messages` 后，才处理 `GROUP_MESSAGE_CREATE`；配置开关不能代替开放平台授权。启用 `direct-messages` 后，已加好友用户也可单聊执行命令；单聊内容不会转发到游戏聊天。

消息互通等功能为主动通知，腾讯有限制，因而官方机器人可能会有些问题

官方适配器不伪造普通成员入群/退群事件，所以 `onebot.notices.group-join-welcome`、`group-leave-unbind` 继续只处理 OneBot 通知。机器人自身加入/退出某群，不等于某个成员加入/退出，不会因此删除玩家绑定。

## 代理与后端

`deployment.role: backend` 的 Spigot 不激活任何机器人连接，由 BungeeCord/Velocity 代理处理消息。共享数据库的所有实例必须使用支持 schema v8 的版本；后端仍执行登录校验，需要保持 `binding.login-platform` 与玩家覆盖规则和代理一致。

例如代理只使用官方机器人，后端可保留 `bot.platform: onebot`、`onebot.enabled: false`，同时显式设置 `binding.login-platform: qq-official`。后端无需填写官方凭证。不要让后端默认的 `active` 规则误判为要求 QQ 号绑定。

## 升级与排障

数据库自动升级到 v8：旧绑定归入 `onebot`，唯一约束调整为 `(player_name, platform)`，官方身份和错误尝试记录支持字符串账号。升级前备份数据库，并停用连接同一数据库的旧版插件；v7 不能读取完成 v8 升级的数据。此迁移不会将 QQ 号绑定复制到官方平台。

`/shitbot status` 分别显示 OneBot 与官方连接状态。新语言文本会按已有规则补齐；若自定义了 `status.template`，可添加 `%qq_official%`。

官方接口的常规错误日志只含 HTTP 状态、数字错误码和安全的 trace ID。需要进一步排查时，在 `config.yml` 顶层设置 `debug: true`，执行 `/shitbot reload` 后查看 `[debug] [QQ official]` 日志：包括网关收发、HTTP 请求/响应、心跳、重连和具体过滤原因，例如 `missing or invalid author.id`、群未授权或消息重复。ClientSecret、AccessToken、会话 ID、媒体凭据、上传地址和图片 Base64 会隐藏，长日志会截断；消息正文仍可能含绑定验证码，排查后请关闭 debug。

错误码 `4014` 表示所订阅事件无权限；`4914`、`4915` 等不会无休止重连，修正应用权限、状态或环境后重载。连接维护错误会退避重连；已明确失败的消息或结果不确定的发送不会盲目重放。

## 对照文档

- [WebSocket 接入](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/websocket.html)
- [访问凭证](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/access-token.html)
- [通用数据与 Intents](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/payload.html)
- [消息规则](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html)
- [群聊消息](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_messages.post.html)
- [群聊上传](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_groups_group_openid_files.post.html)
- [单聊上传](https://bot.q.qq.com/wiki/develop/api-v2/autogen/api/v2_users_user_openid_files.post.html)
- [官方 SDK 的群管理事件结构（已过期）](https://github.com/tencent-connect/botpy/blob/e25f3e84bad7217357d8200a9d12939b58285b84/botpy/manage.py)
- [官方 SDK 的入群事件处理（已过期）](https://github.com/tencent-connect/botpy/blob/e25f3e84bad7217357d8200a9d12939b58285b84/botpy/connection.py)
