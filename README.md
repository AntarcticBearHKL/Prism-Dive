# 奶白桌面 / Cream Launcher

Nothing Phone (4b) 用的极简主页：

- 纯浅色背景（`#FFFAF2`），没有渐变、图标网格、时钟、日期。
- 系统壁纸和锁屏壁纸也同步为同一个纯色。
- 桌面顶部显示系统状态栏，图标为深色。
- 桌面是任务列表：每个任务只占一行，大号细体字，没有背景、卡片或装饰。
- 任务标题取发送的第一句话；太长时单行省略；点击标题进入该任务的对话页。
- 桌面底部保留新任务输入框，左侧工具按钮，右侧清空按钮；发送后留在桌面，任务在后台运行。
- 对话页沿用原来的聊天形式：过程折叠块、消息、工具、清空和输入框；左上角返回桌面。
- 每个任务有独立的会话和工具循环，互不干扰。
- 从屏幕顶部向下拉，搜索条带轻微回弹落下；任务页的聊天记录仍可正常上下滚动。
- 搜索输入框保持空白，不显示占位文字。
- 搜索条只做一件事：按相似度联想应用，点击启动；回车启动第一条。
- 支持中文/英文应用名、拼音、拼音首字母和轻量模糊匹配。
- 背景在搜索出现时不变暗、不位移；键盘以覆盖方式出现。
- 工具目录是一个共享页面，从桌面或任务页都能打开；分类折叠展示，每个工具都有功能说明。
- Glyph 灯序没有独立按钮，由 Agent 的 `play_glyph_sequence` 工具控制。

## 构建 / 安装

```powershell
cd D:\Dev\cream-launcher
.\gradlew.bat assembleDebug
C:\Programs\AndroidSDK\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

在系统设置里把「奶白桌面」设为默认主页即可。它也会以普通应用形式出现在应用列表里，方便先预览。

## 系统 / 锁屏壁纸

`SolidWallpaper.java` 从 `R.color.cream` 读取与主页完全相同的颜色，生成
屏幕尺寸的纯色图，并一次性写入系统壁纸和锁屏壁纸：

```java
manager.suggestDesiredDimensions(width, height);
manager.setBitmap(bitmap, null, true,
        WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK);
```

需要 `android.permission.SET_WALLPAPER` 和 `SET_WALLPAPER_HINTS`。
纯色不受系统/锁屏缩放影响，所以不再需要补偿点距。

只在 `wallpaper_version` 版本变化时重设，所以手动换壁纸后不会被每次启动覆盖。
要强制重设，提升 `MainActivity.WALLPAPER_VERSION` 或清除应用数据。
改颜色只需要改 `res/values/colors.xml` 里的 `cream`，再提升一次
`WALLPAPER_VERSION`。

## 任务标题字体

桌面任务标题使用 `res/font/task_title_light.otf`：Noto Sans CJK SC Light 的
子集，覆盖 ASCII、常用标点和 GB2312 常用汉字（约 1.5MB），所以中英文都是细体。
字体按 SIL Open Font License 1.1 授权，许可证在
`app/src/main/assets/OFL-NotoSansCJK.txt`。子集之外的生僻字会回退到系统字体。

## Glyph 灯序（Agent 工具）

4b 的 Glyph Bar 有 4 个通道：A1 最上、A4 最下。原来的右下角临时按钮已经
删除，现在通过 Agent 的 `play_glyph_sequence` 播放自定义灯序：

- 传入 `frames` 数组，每帧指定 `channels`（`A1`/`A2`/`A3`/`A4`，可多选）和可选的 `duration_ms`。
- `step_ms` 是默认每帧持续时间；例如 120ms 会更快，300ms 会更慢。
- 序列只播放一次，播完自动 `turnOff()`；没有循环/永续模式。

示例：

```json
{
  "tool": "play_glyph_sequence",
  "args": {
    "step_ms": 160,
    "frames": [
      { "channels": ["A4"] },
      { "channels": ["A3"] },
      { "channels": ["A2"] },
      { "channels": ["A1"] },
      { "channels": ["A1", "A4"] },
      { "channels": [] }
    ]
  }
}
```

官方 GDK 没有内置 chaser，所以 `GlyphController` 用主线程 Handler 按帧
`toggle`，最后一帧结束后关灯：

```java
GlyphFrame.Builder builder = manager.getGlyphFrameBuilder();
for (int index : step.channels) {
    builder.buildChannel(BAR_CHANNELS[index]);
}
manager.toggle(builder.build());
// 序列结束后
manager.turnOff();
```

### 调用流程

SDK 使用官方 `glyph-matrix-sdk-2.0.aar`（在 `app/libs/`），代码集中在
`app/src/main/java/com/cream/launcher/GlyphController.java`：

```java
// 1. onCreate 绑定服务
GlyphManager manager = GlyphManager.getInstance(context);
manager.init(new GlyphManager.Callback() {
    @Override public void onServiceConnected(ComponentName name) {
        // 2. 注册设备（4b = A009P）
        boolean ok = manager.register(Glyph.DEVICE_25131);
        // 3. 打开会话
        try { manager.openSession(); } catch (GlyphException e) { /* ... */ }
    }
    @Override public void onServiceDisconnected(ComponentName name) { /* ... */ }
});
```

`AndroidManifest.xml` 里的额外配置：

```xml
<uses-permission android:name="com.nothing.ketchum.permission.ENABLE" />
<meta-data android:name="NothingKey" android:value="test" />
```

`NothingKey` 按 Nothing 官方建议保留，但当前 target 36 已不再依赖它。

播放前会自动检查会话：如果 Glyph 服务因为桌面界面重建而断开，`play_glyph_sequence`
会重新 `unInit` + `init` 绑定一次，并在约 3.5 秒内轮询重试，连接成功后照常播放。
多个 MainActivity 实例重叠时，只有最新的控制器会解绑服务，旧实例销毁不会拆掉新实例的连接。

### Glyph 权限

当前 `compileSdk` / `targetSdk` 都是 **36**。Nothing OS 16 对 target 36+
的应用取消了 Glyph API key 限制，所以 **不需要开启 Glyph 调试**，也不会
48 小时后失效。已实测：

```text
targetSdk=36
nt_glyph_interface_debug_enable=0
CreamGlyph: register(A009P) = true
CreamGlyph: Glyph session opened
```

GDK 唯一的限制是应用必须在前台：离开这个桌面时跑马灯会停止并关灯，这是
Nothing 的 SDK 规则，不是调试模式。

如果以后把 targetSdk 改回 35 或更低，才需要旧流程：test key + 调试开关
（48 小时后自动关闭）：

```powershell
C:\Programs\AndroidSDK\platform-tools\adb.exe shell settings put global nt_glyph_interface_debug_enable 1
```

也可以双击项目根目录的 `enable-glyph-debug.bat`。

### 移除 Glyph 能力

Glyph 相关代码集中在：

- `GlyphController.java` 和 `MainActivity.setupGlyph()` 的控制器生命周期
- `app/libs/glyph-matrix-sdk-2.0.aar` 和 Manifest 里的 Glyph 权限 / NothingKey
- Agent 工具定义里的 `play_glyph_sequence`

## 桌面 Agent

桌面是一块奶白任务列表，每个任务只有一行大号细体标题；在底部输入框发送后
不跳转，任务标题直接出现在桌面上，Agent 在后台运行。点标题才进入该任务的
对话页，对话页保留原来的过程折叠块、消息、工具和输入框形式，左上角返回桌面。
每个任务各自持有一份消息和会话 id，互不影响。任务列表目前保存在内存中，
桌面进程被系统回收或重装后会清空。它接的是 OpenCode Go 的
`deepseek-v4.1-flash`：

```text
POST https://opencode.ai/zen/go/v1/chat/completions
Authorization: Bearer <OpenCode Go key>
x-opencode-session: <每次新对话生成的稳定 id>
```

当前这台机器的 key 已从本机 OpenCode 的 `credential` 表里取出（启用的
`opencode-go / AUHarken`），通过 `adb` 写进应用的
`shared_prefs/cream_launcher.xml`，所以打开就能用。key 只存在手机本机，
不写进源码，也不进 APK。

换 key 或清除数据后：长按桌面或任务页输入框左侧的工具按钮，会弹出一个
单行输入框；粘贴新 key 保存即可。没有 key 时发送消息也会自动弹出这个输入框。

输入框左侧的工具按钮会打开共享工具目录页面，桌面和任务页都能进入。当前是
**8 个分类、37 个工具**，打开时所有分类默认折叠：

- **应用**：`open`、`list_apps`、`app_manage`、`permission_manage`
- **设备**：`device_status`、`get_location`、`clipboard`、`play_glyph_sequence`
- **系统**：`set_volume`、`set_brightness`、`set_network`、`set_dnd`、`set_flashlight`、`media_control`、`set_alarm`、`cancel_alarm`、`set_timer`、`set_wallpaper`、`lock_screen`
- **网络**：`web_search`、`fetch_webpage`
- **文件**：`list_files`、`read_file`、`write_file`、`transfer_files`、`delete_files`
- **通信**：`search_contacts`、`send_sms`、`call`、`search_messages`、`calendar_events`、`calendar_edit`
- **通知**：`list_notifications`、`notification_action`、`send_notification`
- **高级**：`set_setting`、`run_shell`

每个工具都有功能说明和参数列表；点分类标题展开/折叠，左上角返回。任务页输入框没有发送按钮，按键盘回车/发送键直接发送；工具和清空按钮独立放在输入框两侧，各自是小圆角矩形。桌面输入框同样回车即创建任务。

`web_search` 默认用 DuckDuckGo HTML，免费免 key；`fetch_webpage` 用 OkHttp + Jsoup 读正文。
需要通讯录、短信、日历、定位、通知等权限的工具会弹系统授权；`lock_screen` 需要设备管理员，`set_brightness`/`set_dnd` 需要特殊访问，`set_network` 在系统限制时会打开设置页。
`permission_manage` 只读，列出应用权限，不做授予/撤销。`run_shell` 以应用身份执行，不弹确认，不提权。`set_setting` 写 secure/global 需要 `WRITE_SECURE_SETTINGS`（可用 adb 授予，不需要 root）。`app_manage` 只保留正常的安装/卸载系统确认。

Agent 能力和 B 站客户端的 Agent 一样，是一个可见的工具循环：

- 每一轮的请求模型、思考、工具调用和工具结果统一收进一个「过程」折叠块，默认折叠，点开才展开。
- 最终回复单独显示在任务页「过程」块下面；桌面只保留任务标题。
- 模型的 `reasoning_content` 在过程块里显示为折叠的「思考」。
- 工具调用和工具结果各是一张折叠卡，可展开看完整 JSON，也可切「原始 JSON」。
- 任务页输入框右侧的垃圾桶会断开当前 HTTP 连接、丢弃迟到的结果，并删除当前任务、返回桌面。
- 桌面输入框右侧的垃圾桶会停止所有任务并清空桌面列表（有确认框）。
- 工具循环不设轮次上限；任务在后台运行时切回桌面不会中断。

请求体是标准 OpenAI tools 格式，`tool_choice` 为 `auto`，`temperature` 0.4；
带 `tool_calls` 的 assistant 消息会原样回传，但不会回传 `reasoning_content`。

## 操作

- **任务**：在桌面底部输入框回车，任务标题立刻出现在桌面上，人留在桌面，Agent 在后台运行；点标题进入对话页。
- **返回**：对话页左上角箭头或系统返回键回到任务列表；输入框有焦点/键盘打开时，第一次返回只收键盘。
- **工具**：桌面或任务页输入框左侧的工具按钮打开共享工具目录；点分类折叠，左上角返回。
- **清空**：任务页垃圾桶停止当前任务并删除它，回到桌面；桌面垃圾桶停止所有任务并清空列表（有确认框）。
- **下拉**：从屏幕顶部向下拉，搜索条落下，键盘自动出现。任务页的聊天记录正常上下滚动，不会误触搜索。
- **搜索返回**：左上返回箭头 / 系统返回键收起整个搜索页，页面向上滑出并淡出，键盘同时落下。
- **输入**：最多 5 条最相似结果；支持 `wx` 找微信、`zfb` 找支付宝、`gole` 模糊找 Google。
- **回车**：搜索页启动第一条结果；桌面输入框创建任务。
- **点击结果**：启动应用，搜索层收起；返回时是干净的奶白桌面。
- **点搜索层外面**：收起搜索。

主页本身是根页面：如果它被设为系统默认桌面，在干净主页上按系统返回不会有“上一页”可退。
目前 target 36 使用 `OnBackInvokedCallback` 在主页直接消费返回手势，不会结束并重新启动
home task（之前会把任务 212 关掉、系统再建一个一模一样的任务 213）。
任务对话页不是根页面，按返回会先回到任务列表。
需要切回别的桌面只能去系统设置改默认主页。
