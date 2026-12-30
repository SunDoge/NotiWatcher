# NotiWatcher

Android 通知监听与转发工具。用 Kotlin、Jetpack Compose 和 Material 3 构建，支持 Android 7.0（API 24）及以上版本。可以只在本机查看通知，也可以通过 JavaScript 规则把选中的通知转发到 Airpost 或自定义 HTTPS Worker。

## 第一次使用

1. 点击底部「来源」，按应用名或包名搜索，点按整行即可加入或移出监听白名单。设置即时保存。没有桌面图标的应用可以输入完整包名手动添加。「只看已选」可以快速检查白名单，长按应用可复制包名。
2. 在「通知」页开启系统通知使用权。回到应用，确认正在监听的应用数量。点击「发送测试通知」可检查系统回调。Android 13 及以上可能另外请求发送通知权限。
3. 在「转发」页选择目标，填入地址和凭据，保存配置。点击「测试连接」并确认，会发送一条模拟消息。到「记录」查看结果。
4. 点击「添加示例」选择 Weverse 或小红书订单，也可「导入 JS」。添加后默认停用。先用「选择通知试跑」检查规则与请求体，再启用脚本。

| 操作 | 是否发起网络请求 | 验证内容 |
| --- | --- | --- |
| 发送测试通知 | 否 | 系统发送权限与监听回调 |
| 选择通知试跑 | 否 | 选定通知是否命中脚本、生成的正文和请求头名称 |
| 测试连接 | 是 | 用内置模拟数据验证已保存的地址和凭据，独立于来源筛选和用户脚本 |
| 接收新的应用通知 | 命中才发送 | 来源筛选、已启用脚本、队列和接收端 |

## 监听白名单

新安装时白名单为空，暂停收集应用通知和自动转发。升级时沿用原来勾选的应用，旧版「允许所有来源」不再生效。白名单只控制 NotiWatcher，不影响系统通知栏。

Android 仍可能把其他应用的通知回调交给监听服务。服务先核对包名，未选应用的通知不会解析标题、正文或头像，也不会加入最近通知、本地历史或转发队列。内置监听测试只确认回调，不进入历史或转发。移出白名单会取消该应用待发送的任务，已发出的请求无法撤回。

## 转发目标

### Airpost

填入站点地址（如 `https://push.example.com`）会自动使用 `/api/push/default`。指定主题时填写完整的 `https://push.example.com/api/push/orders`。在 Airpost 的「设置 → 推送 Token」创建有目标主题权限的 Token，并检查设备是否订阅了该主题。

应用在发送时添加 Bearer 凭据，脚本无法取得推送 Token。更换地址或主题需重新输入 Token。清除 Token 会暂停 Airpost 转发，离开 Airpost 模式会删除该 Token。切换模式后需重新启用脚本。

当前采用 HTTPS 上的普通消息推送，Airpost 服务端可读取标题、正文与标签。请不要转发验证码等敏感内容。记录中的「匹配 N 台设备」来自服务端响应，设备是否显示通知还取决于浏览器订阅、权限与系统设置。匹配 0 台设备时，先检查主题订阅。

### 自定义 Worker

填写完整的 HTTPS 接口地址。内置示例和连接测试使用签名密钥。脚本也可以自行构造无需签名的请求。应用不跟随重定向。

内置 Worker 示例用以下三个请求头。接收端应对实际接收的 UTF-8 请求体计算摘要，校验时间戳，并按事件 ID 幂等处理重试。

| 请求头 | 内容 |
| --- | --- |
| `X-Timestamp` | Unix 秒数 |
| `X-Event-Id` | 通知 key、发布时间、标题和正文构成的 JSON 字符串数组的 SHA-256 |
| `X-Signature` | 用密钥对时间戳、事件 ID、请求体 SHA-256 以换行符连接后的字符串计算 HMAC-SHA256，摘要均为小写十六进制 |

## 编写规则

参考 [类型定义](examples/notiwatcher.d.ts)、[Weverse](examples/weverse.js) 和 [小红书订单](examples/xiaohongshu-order.js)。小红书示例按包名及「有人下单」字样匹配，需用实际通知确认。头像仅在受支持的消息通知中提取，Airpost 示例省略头像以控制消息大小。

下面的 Airpost 脚本只处理指定来源。将示例包名替换成「来源」页复制的包名，保存为 UTF-8 编码的 JS 文件。

```js
function forward(notification, context) {
  if (context.destination !== "airpost") return null;
  if (notification.packageName !== "com.example.orders") return null;
  if (!notification.text) return null;

  return {
    body: JSON.stringify({
      title: notification.title || "新通知",
      body: notification.text,
      tags: ["NotiWatcher"],
    }),
  };
}
```

- 在脚本中定义同步函数 `forward(notification, context)`。返回 `null` 表示忽略，命中时返回含字符串 `body` 的对象。自定义 Worker 可额外指定字符串键值的 `headers`。Airpost 模式由应用设置请求头。
- 脚本限制为 128 KiB，QuickJS 内存限制为 16 MiB，单次求值超时 500 毫秒。请求体上限为 1 MiB，接收服务可能有更严格的限制。Airpost 的 Web Push 消息需要为元数据和加密开销预留空间，建议只推送简短正文。
- 仅导入可信代码。脚本能读取传给它的通知字段。不要把密钥或 Token 写进 JS 或地址。旧版已导入脚本不会被升级覆盖，需要 Airpost 支持时可重新添加内置示例。

## 投递与本地数据

- 允许来源的通知按已启用脚本写入 SQLite。WorkManager 在有网络时处理，最多并发 3 个任务。未命中的任务会移除。通知列表按系统 key 合并，转发则按脚本 ID 和事件 ID 去重。内容或发布时间变化会产生新的事件 ID。
- 网络异常、HTTP 408、425、429 和 5xx 最多尝试 6 次。默认退避为 30 秒、1、2、4、8 分钟，数字形式的 Retry-After 可延长等待。系统节电或网络限制可能继续推迟执行。脚本异常、证书问题和其他 4xx 可在修正后手动重发。
- 重试使用相同事件 ID，重新执行脚本并生成新时间戳。并发请求可能乱序，服务端已收到但客户端未收到响应时可能重复投递。强制停止后需重新打开应用。监听断开期间未被 Android 投递给应用的通知无法保证补回。
- 「通知」默认在内存保留最近 100 条。开启本地保存后，新通知加密写入 SQLite 的 `history` 表，最多保留 100 条。移出白名单后，该应用已有的历史在列表和脚本试跑中隐藏，重新勾选后可查看仍保留的记录。关闭本地保存会删除已存历史。「清空」会同时移除内存和数据库中所有应用的历史，包括隐藏的记录。
- 「记录」保留所有待发送任务和最近 200 条已结束记录。待发送和失败任务的通知内容加密保留，供重试使用。成功或取消后移除队列中的正文。清空已结束记录会一并移除失败任务，保留待发送任务和独立的去重记录。去重记录在后续入队时按 7 天窗口清理。
- 更换地址、停用脚本或排除来源会取消不再符合条件的待发送任务。已发出的请求无法撤回。清空通知列表不影响转发队列。
- 通知内容和转发凭据由 Android Keystore 中的本机密钥加密。包名、脚本、目标地址、时间和投递状态等元数据保存在应用私有空间。应用禁用云备份和设备迁移。

## 构建与测试

需要 JDK 17、Android SDK 36 和项目内的 Gradle Wrapper。将 SDK 路径配置到本机 `local.properties` 或 Android SDK 环境变量。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:assembleRelease
```

第二条命令需要运行中的模拟器或测试设备。测试使用模拟数据，无需线上凭据。Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，Release APK 默认未签名。提交代码使用项目 `mise.toml` 指定的 Cocogitto，执行 `cog check` 检查提交记录。

[内存测试报告](docs/memory.md) 记录了仅运行监听服务、浏览来源列表和返回后台时的内存占用，以及开启 R8 的对照结果。
