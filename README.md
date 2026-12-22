# PRISM DIVE · 棱跃

> 新时代 Agent 桌面：一句意图穿过棱镜，跃成行动。

Nothing Phone (4b) 上的 Agent-native 桌面。

- 安装包名（applicationId）：`com.prismdive.launcher`
- 代码 namespace / Java 包名保留 `com.cream.launcher`（组件类名为 `com.prismdive.launcher/com.cream.launcher.*`）

## 首页结构

- **单一议程流**：`AgendaHomeView`（RecyclerView）按日期纵向排列
  - 每天的条目由 `AgendaFeed` 从以下数据源合并生成，并按类型使用完全不同的卡片样式：
    1. **待办卡片**（`MiniAppStore.todos()`）：按创建日期一张浅绿卡片，直接内联当天待办清单（最多预览 4 项，超出显示「查看全部 N 项」）；点圆圈直接完成 / 恢复，完成项淡化加删除线并显示 `x / y 已完成`；全部完成后卡片进入完成态；底部「全部待办 →」或点卡片空白打开独立待办页
    2. **日程卡片**（`MiniAppStore.calendarOccurrences()`）：金色轻卡片，按时间点排序，显示标题与备注
    3. **通知卡片**（`NotificationCenter`，当前 + 历史去重）：只出现在今天及以前；同一应用 + 同一标题的多条通知折叠为一张浅蓝灰卡片，带应用首字/颜色图标、`+N` 合并数、最新正文，底部有「知道了」按钮。点开卡片在详情弹窗也能点「知道了」，或直接在时间流左右滑动整条通知卡片，都会把该分组标记已读并立即隐藏；`notification_log.db` 的 `notification_reads` 表按「应用 + 标题」分组记录已读的最新一条通知，之后同一分组再来通知时只从该已读通知的下一条开始累计显示。**打开任意应用（由无障碍窗口事件或桌面启动器检测）会自动把该应用所有通知分组标记已读**，当前正在使用应用新到的通知也会直接视为已读。没有「全部已读」入口
    4. **报告 / 回复卡片**（`AgentSurfaceStore` 中仍在活跃状态的 report / reply）：暖珊瑚色 `AGENT 报告 / 回复` 卡片，放对应会话提问时间，显示标题 + 两行摘要；点卡片或「阅读全文 →」在底部弹窗以 Markdown 打开全文。**报告只能归档**：卡片右下角常驻「归档」按钮，详情弹窗底部也有「归档」；归档后状态变为 `archived`、立即从首页时间流消失，归档页（抽屉 archive）继续保留并显示 `ARCHIVED`。归档后在底部显示 5.2 秒的深色撤销条，点「撤销」可恢复原状态。已归档 / 已关闭 / 已替代的旧报告不再常驻首页
    5. **其他活跃 Agent surface**（提问、确认、表单、HTML 等）：暖白卡片，类型标签 + 标题 + 摘要 +「查看 →」，点开走详情
  - 日期表头下方不设筛选栏或「整理」入口，直接进入按天时间流；报告在各自卡片上单独「归档」，没有「全部已读」
  - 所有时间统一为 24 小时制 `HH:mm`
  - 左侧时间列 + 右侧卡片：时间 / `TODO` 标签统一 `#A9A9A9`；待办浅绿、通知浅蓝灰、报告暖珊瑚、日程浅金，报告 / 通知 / 待办 / 日程不再共用同一种行样式
  - 只有当天日期数字使用珊瑚色；其余日期、周几、天气统一灰色
  - 每一天表头：左侧大号日期数字，右侧上方周几、下方当日天气（今天用当前天气，其余日期用 Open-Meteo 每日预报，覆盖过去 14 天到未来 16 天）
  - 某一天的标题滚到顶部后会固定在顶部，吸顶后整块顶部（包含状态栏区域）统一使用相同的暖白纯色背景；直到这一天的内容全部滚完，被下一天的标题顶上去
  - 屏幕 30 秒无操作后自动滚回今天（当前日期）的标题位置；任何触摸或按键会重新开始计时
  - 首次进入 / 今天上方的行还没稳定时自动锚定在今天表头；用户手动上滑查看历史后不会被后台刷新拉回，30 秒静置后才回到今天
  - 顶部磨砂模糊带在未吸顶时显示：状态栏可见，模糊带越向下越透明，没有硬边；全屏页面隐藏状态栏
  - 底部磨砂抽屉 peek 和橙色语音 mic（`HomeDrawer`）
    - 收起状态的 peek 上直接显示抽屉头部：左侧「聊天列表」标题 + 暖色数量徽标，右侧四个快捷图标（proactive / ragmem / 设置 / archive），橙色语音 mic 居中原叠在圆角顶部；聊天列表本体只在抽屉上滑展开时淡入
    - 在 peek 上向上滑动一定距离（48dp）或轻点即可自动展开「聊天列表」抽屉；从抽屉任意位置下滑一定距离（48dp）自动关闭（列表先滚回顶部），顶部把手 / 标题区域、点遮罩或返回键也能关闭
    - 抽屉顶部为 30dp 圆角，上方的浅灰阴影随圆角轮廓贴合；mic 不投射阴影
    - 抽屉内容为聊天列表（原 history 页的会话记录）：每行只有标题 + 最多两行内容预览，没有编号圆圈、时间、状态标签或删除线；点击一行打开对应对话
    - 抽屉标题行右侧有四个右对齐图标按钮：proactive（主动偏好设置）、ragmem（RAG 记忆）、设置（内含「LLM Provider」「AR Provider」「Live Provider」三个独立配置入口）、archive（报告 / 通知归档页）
    - **Provider 设置**：整套实现与 UI 原样移植自哔哔姬手机端（`ProviderSettingsActivity` + 本地 `ProviderServer` + `ProviderStore` + `ProviderEngine` + `ProviderClient`，WebView 加载 `assets/provider/index.html` 与 `catalog-data.js`）。支持提供商卡片、模型开关/刷新、添加提供商、连接测试、Debug 直连对话与模型发现；状态通过 `/api/state` 持久化到 `bibiagent_provider_v1` 偏好设置。三套配置分开存储：**LLM Provider**（`state_json`，普通对话 / 工具 / 视觉 / 推理；例如 OpenCode Go 的 DeepSeek V4.1 Flash，首次打开时把原有 `agent_api_key` 作为 legacy AI 导入）与 **AR Provider**（`ar_state_json`，用于首页语音转写，例如 OpenCode Go 的 MiMo-V2.6-Flash，独立配置、不继承旧 key）以及 **Live Provider**（`live_state_json`，专供悬浮窗实时接管，例如 Google AI Studio 的 Gemini 4 Hydrogen，界面标题为 Live Provider（实时悬浮窗））
    - **AR Provider 音频测试**：AR Provider 的界面与 LLM Provider 相同（标题显示 AR Provider（语音识别 · 需支持音频输入）），但所有连接测试都会额外执行「音频输入」步骤：向当前模型发送 1 秒 16kHz WAV 的 `input_audio`，能正常接受则通过；模型不支持音频（如 HKL 的 deepseek）时该步骤失败并提示「音频输入测试失败 / 当前模型不支持音频输入」，添加提供商时不能通过测试保存
    - **全局模型调用**：Agent 对话（`AgentRun` / `AgentChatController`）、通知分析（`NotificationAnalyzer`）、照片分析（`PhotoAnalyzer`）、主动层规划（`ProactiveEngine`）读取 `ProviderStore` 的 LLM Provider 启用项；首页语音 mic（`VoiceInput`）读取 AR Provider 启用项，均经 `ProviderClient` 调用，不再使用写死的 OpenCode Go endpoint / `agent_api_key` / `mimo-v2.6-flash`。未配置可用 AR Provider 时点击 mic 只提示「未配置 AR Provider，请先在 设置 → AR Provider 中配置」，不录音。悬浮窗 Live 通过 `LiveAgentConfig` 只读取 **Live Provider**（`live_state_json`），与普通 LLM / AR 完全隔离
    - 报告 / 回复不再放在抽屉里，只在首页时间流中查看
    - 抽屉与顶部模糊直接采样首页议程列表快照并做高斯模糊（`DrawerBlurView` 的 `RenderEffect`），没有弥散渐变
- **全局悬浮球（实时接管 / 快捷对话）**：无障碍服务（`CreamAccessibilityService`）在其他应用前台时通过 `TYPE_ACCESSIBILITY_OVERLAY` 显示可拖动圆形悬浮球（`AgentLauncherOverlay`，右侧约 55% 高度，松手吸附最近屏幕边缘）。**点击悬浮球直接开始 PRISM DIVE Live 实时接管**（不弹系统录屏确认、不出现选择器，直接看屏并在任意 App 上方出现可拖动的实时胶囊 HUD）；**长按悬浮球保留原来的快捷对话浮层**（`AgentOverlayActivity`，非全屏圆角卡片，四周留边、背景变暗、自动聚焦输入框）。悬浮球在 PRISM DIVE 桌面自身、实时接管进行中与锁屏时隐藏，回到其他应用时自动重新出现。

## 实时接管（PRISM DIVE Live）

默认配置：**直接操控（Drive）+ 陪伴注释（Annotations ON）+ 主动陪伴（Proactive ON）**。实时模型不再绑定单一型号：`LiveAgentConfig` 从独立的 **Live Provider**（`live_state_json`）读取当前启用的 Provider / 模型 / Key / Base URL，`prism_live_agent` 的 `model` 保存 HUD 里选中的模型覆盖（例如 Google AI Studio 的 Gemini）。HUD 面板点击模型名称可切换预设 **Gemini 4 Hydrogen (`gemini-4-hydrogen`)** / **Gemini 3.5 Flash (`gemini-3.5-flash`)**，也可输入任意其他 Gemini 模型 ID；旧版安装若没有 `live_state_json`，仍兼容 `prism_live_agent` 里的 OpenCode Go Key / 模型（预设 Kimi K3.2 Flash / Qwen4 Max）。HUD「填写 Key」会写回 Live Provider 的 Key，不会改动 LLM / AR Provider。

- **启动流程**：点悬浮球 → `LiveStartActivity`（缺 Key 时先弹出 Live Provider Key 对话框，保存到 `live_state_json` 默认 Google/Gemini Provider；正常启动为透明无内容 Activity，不闪现卡片）→ 仅缺麦克风权限时才询问（可拒绝，降级文字模式）→ **直接**启动 `LiveSessionService`（`specialUse|microphone` 前台服务）→ `LiveAgentSession` 初始化并提前预热 Responses WebSocket，`LiveStartActivity` 轮询到会话激活后约 70ms 即关闭（不再固定等 520ms）→ `LiveScreenSource` 通过已开启的无障碍服务 `AccessibilityService.takeScreenshot()` / `takeScreenshotOfWindow()` 连续看屏（活跃回合约 336ms/帧，空闲 1200ms/帧；无需 MediaProjection、**没有系统授权确认弹窗 / 单应用选择器 / 投屏指示 / 系统提示音**）并启动 `LiveAgentSession` → 悬浮球变成实时胶囊 HUD（`LiveHudOverlay`，`TYPE_ACCESSIBILITY_OVERLAY`）；点胶囊展开圆角面板。若无障碍服务未连接，会提示并打开无障碍设置；旧的 MediaProjection 启动路径保留在 `LiveSessionService` 中但默认不再使用。
- **HUD 面板**：状态点 + 状态标签（正在看屏 / 陪伴观察中 / 思考中 / 正在操作 / 等你确认 / 已暂停 / 连接异常）+ 模型与首字延迟（WS/HTTP）+ 当前界面 / 画面年龄 / 节点数；模式与开关 chips（操控 / 讲解、思考 ON/OFF、注释 ON/OFF、主动陪伴 ON/OFF、语音回复 ON/OFF）；最近用户话语、棱跃陪伴字幕、实时语音识别字幕、当前动作结果；风险审批条（取消 / 允许）；文本输入 + 发送；语音切换、打断、填写 Key、结束实时。漂浮胶囊放大为 64dp 高、18sp 标题 / 14sp 状态 / 13sp STOP；展开面板几乎满宽（左右 6dp 边距）、20sp 标题与陪伴字幕、17sp 输入框、58dp 输入栏和更大的 chips / 按钮，点开时以 0.78→1.0 的放大动画展开（胶囊出现也带 0.86→1.0 放大动画，均无点击音效）。
- **屏幕流**：默认 `LiveScreenSource` 使用自适应无障碍截图节拍（活跃 336ms、空闲 1200ms，最小间隔 334ms；超时/安全窗口自动重试或结束）；Android 14+ 优先用 `takeScreenshotOfWindow()` 只截目标 App 窗口再补到全屏画布（HUD/标注不进入模型画面，同时保持 0–1000 坐标对齐），失败自动回退全屏 `takeScreenshot()`。动作后、画面栅栏变化、面板收起、新请求或应用切换时通过 `requestCaptureNow(force)` 抢占下一次截图并强制产出新帧；HUD 面板打开且空闲、回到 PRISM DIVE 自身 UI、锁屏/暂停时停止轮询，恢复时立即强制抓帧。帧缩到 540px 短边、变化触发 + 2.2s 心跳生成 72 质量 JPEG（超 88KB 自动降质/缩小），仅在内存持有，不落盘；旋转时重算尺寸并推进代数；生成代数 `generation` 作为画面栅栏（FrameFence），应用切换 / 显示重建时淘汰旧坐标计划。保留 MediaProjection VirtualDisplay + ImageReader 兼容路径。
- **感知**：每轮在独立 `prism-live-context` 线程抓取 `CreamAccessibilityService` 精简无障碍树（eid、0–1000 坐标、角色 / 标签 / 可点可输入可滚动标记）再回到主线程校验和组装 Prompt；普通回合最多 120 节点 / 4800 字，续行回合裁剪为 3600 字 + 最近 4 条脉络，主动回合 64 节点 / 2800 字，并记录 `context snapshotMs/prepMs/frameAgeMs/jpegBytes/promptChars` 指标。`targetRoot()` 在焦点式 HUD 面板成为活跃无障碍窗口时自动回退到下方目标 App 的 `TYPE_APPLICATION` 窗口，不会把 HUD 自身当成目标界面。
- **模型与实时传输（Live Provider 通用配置）**：当 Live Provider 是 Google AI Studio（`google-generative`）时，`LiveModelClient` 直接调用 Gemini `:streamGenerateContent?alt=sse`（`x-goog-api-key`，`systemInstruction` + 屏幕 JPEG `inlineData` + 文本提示，默认 `thinkingBudget: 0` 降低首字延迟；思考开启时用 `thinkingLevel: medium/low + includeThoughts` 流式输出；400/422 自动切换 thinking 变体，429/5xx 自动重试一次）。若 Live Provider 不存在但 `prism_live_agent` 仍有旧 OpenCode Go Key/模型，则沿用旧路径：首选 OpenCode Go Responses **WebSocket**（`wss://opencode.ai/inference/go/openai/v1/responses`，模型 ID 取 `LiveAgentConfig.resolve().modelId`，`reasoning.effort=none` 关闭思考换低延迟，逐行流式返回，支持 `response.interrupt`）。会话开始即 `warmUp()` 预连 WebSocket，回合不再等待握手；请求直接发送现有 JPEG 字节（不再复制）。连接失败、握手错误、首字前断流或请求被拒时自动降级到 OpenCode Go 的 Anthropic Messages 兼容路径：`https://opencode.ai/inference/go/anthropic/v1/messages` 流式 SSE（`thinking: disabled`，不支持时自动尝试 `output_config.effort=low` 与默认回退）。WS 在两次对话间保持复用；打断后的新请求会排队到旧响应终止或超时再发送。Prompt、HUD/通知/对话标题里的模型名称都根据当前配置动态生成，不再写死 Qwen；切换模型会重建 WebSocket 并按当前模型重新预热。
- **流式动作 DSL（`LiveDsl`）**：模型逐行输出紧凑命令，换行即解析并**边生成边执行**，不等整段完成：
  - 说话：`say 文本`、`done [文本]`、`ask 文本`、`silent`
  - 陪伴标注（0–1000 坐标）：`circle x y r [标签]`、`highlight x1 y1 x2 y2 [标签]`、`arrow ...`、`line ...`、`label x y 文本`、`tapmark x y [标签]`、`clear`
  - 屏幕控制：`tap e12|x y`、`longpress e12|x y`、`type e12 文本 [| submit]`、`enter`、`scroll up|down|left|right [eid]`、`swipe x1 y1 x2 y2 [ms]`、`back`、`home`、`recents`、`notifications`、`open 应用名/包名`、`wait ms`、`confirm 文本`、`mode drive|guide`
- **自动续行与动作执行提速**：同一界面内允许模型一次最多输出 3 条连续低风险控制命令（如 tap 聚焦 → type → enter，超出部分提示等新画面），每个动作执行前会 `refresh()` 目标无障碍节点，失效节点不再按旧坐标/旧对象执行；`open` 后仍忽略本轮后续控制命令。动作后不再固定睡 320–520ms，而是事件驱动 `settleAfterAction()`：至少等 140ms，随后无障碍 UI 事件安静约 110ms 即继续（`open` 会先等目标包名真正到前台，最长 900ms）；执行动作的 `hold` 防误触窗口保留。一轮动作执行完且模型未输出 `done/ask/silent` 时，立即推进画面栅栏并强制抓新帧，取消原来固定 300ms 续行延迟，由帧回调唤醒下一轮（单次用户请求最多 12 步，含步数上限与重复动作检测）；纯讲解/标注/问答不续行。
- **本地即时命令（L0，无需模型）**：返回、回桌面、最近任务、通知栏、上/下翻页、上滑/下滑、打开/启动某应用；语音/文字说“停 / 停止 / 暂停 / stop”立即打断当前生成或动作，不调用模型。
- **陪伴标注层（控件树绑定 + 跟随滚动/拖动）**：`LiveAnnotationOverlay` 独立全屏 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` 覆盖层，Canvas 绘制圆环脉冲、高亮框、箭头、线段、圆角标签与点击波纹，带淡入淡出与 TTL（约 1.15–5.4 秒），切 App / 新建请求 / 停用时清空；不拦截触摸。每条标注创建时用 `CreamAccessibilityService.findNodeForPoint()/findNodeForRect()` 在当前目标窗口控件树里解析它框选/指向的是哪个控件（优先级：标签匹配 > 可点击/可编辑 > 更小、更贴近的控件，跳过整屏容器），把圆心、框角、箭头两端等换算成相对该控件 bounds 的比例坐标并保存 `AccessibilityNodeInfo`。之后由无障碍 `TYPE_WINDOW_CONTENT_CHANGED` / `TYPE_VIEW_SCROLLED` / `TYPE_WINDOW_STATE_CHANGED` 事件（32ms 合并）和 90ms 跟踪节拍调用 `refresh()` 刷新节点 bounds，标注随控件滚动/拖动实时移动；控件滚出屏幕、被移除或页面切换时节点失效（直接 refresh 失败后仅在身份唯一时按 viewId/role/label 兜底重定位），对应标注立即一起消失，不会留在旧位置。
- **思考默认隐藏 / 可选屏幕打字显示**：默认「思考 OFF」——请求关闭推理（WS `reasoning.effort=none`，HTTP `thinking: disabled`），不消费也不显示任何思考内容；Prompt 也要求默认不输出“我先看看 / 好，往下滑”这类过程旁白，中间步骤只保留标注和动作，完成时用一句最终 `say` 汇总。打开 HUD 面板的「思考 ON」后，下一轮改走 Anthropic Messages 流式路径（`thinking: enabled + budget_tokens=512`，失败时回退 `effort=low` 或关闭思考），把 `thinking_delta` 通过 `LiveThoughtOverlay` 在屏幕下方用**打字机效果逐字打出来**（触摸穿透、结束约 2.2 秒后淡出）；再次关闭立即清空并恢复默认隐藏。该开关默认关闭并持久化在 `prism_live_agent`（`thinking=false`）。
- **HUD 刷新与面板滚动**：`LiveHudOverlay.notifySessionChanged()` 以 70ms 合并刷新状态和按钮，前台通知状态更新以 600ms 节流（同标签 1.5s 内不重复 notify）；放大后的面板外层改为 `ScrollView` 并按屏幕高度 64% 动态限制最大高度（内容更短时自动恢复 wrap_content），横屏/小屏 + 输入法弹出时不会被截断或遮挡。
- **主动陪伴事件驱动**：`observationLoop` 每 850ms 只比较目标 App 的 UI 事件序列（`uiEventSeq`，忽略自身 HUD/标注和输入法事件），界面变动时重置稳定计时且**不遍历无障碍树**；只有连续 3.2s 没有任何外部 UI 事件、冷却 16s / 用户静置 7s 满足后，才调用一次 `peekSnapshot()` 做去重与敏感包判断并发起主动回合，避免原来每 1.9s 在主线程完整抓树。
- **语音与打断**：`LiveVoiceEngine` 优先使用系统 `SpeechRecognizer` 连续识别（中文、partial results）；连续监听时 `STREAM_SYSTEM`/瞬时流已静音，普通重启只等 36ms 就重新 `startListening()`（首次启动/暂停恢复才等 300ms），识别结束后的重启间隔从 160–220ms 降到 65–75ms，大幅缩短对话空窗。barge-in 防误触：停止词 partial 立即打断；普通 partial 需要两次一致且间隔 ≥90ms 的更新（或 final 到达）才取消当前生成/动作并调用 WS `response.interrupt`，避免环境里一次偶发 partial 误打断；final 作为新请求发出；连续 3 次系统识别失败或设备不支持时自动降级为点击录音（复用 `VoiceInput` + AR Provider 转写）。`LiveTts` 可选播报（默认关闭，开启时自动暂停识别防回声）。审批弹窗支持语音/文字“允许 / 取消”。锁屏、回到 PRISM DIVE 自身 UI 时自动暂停收音与生成。**语音不发给实时视觉模型**：实时模型（Gemini 4 Hydrogen / Gemini 3.5 Flash 等）只接收系统语音识别后的文本 + 屏幕 JPEG + 无障碍树，不需要音频输入能力；系统 SpeechRecognizer 不可用时才回退到 AR Provider 的独立语音转写。
- **静音体验（无叮咚提示音）**：连续语音开启期间会抑制 `SpeechRecognizer` 每次重启/结束的提示音——持续静音 `STREAM_SYSTEM`（不影响通知、来电铃声、音乐、闹钟），并在每次开始/结束识别的短暂窗口内静音 `STREAM_NOTIFICATION` / `STREAM_RING` 后自动恢复；启动前延迟 300ms 等静音生效；暂停麦克风、切换点击录音、结束实时或销毁服务立即恢复。HUD 胶囊/面板所有按钮禁用系统点击音效（`setSoundEffectsEnabled(false)`）；TTS 默认关闭。进程异常退出时 `CreamApp` 启动会自动恢复被静音的 system 流。看屏改用无障碍截图后不再触发 MediaProjection 系统授权弹窗，因此该系统提示音也完全消失。
- **屏幕常亮**：实时接管整个会话期间不让屏幕自动息屏——`LiveSessionService` 持有 `SCREEN_BRIGHT_WAKE_LOCK`（`PrismDive:live-screen`），同时 HUD 胶囊/面板窗口带 `FLAG_KEEP_SCREEN_ON`；结束实时、切换失败或服务销毁时立即释放。手动按电源键锁屏仍会结束会话并释放常亮。
- **人类优先**：HUD 胶囊常驻 STOP（结束实时并释放看屏/麦克风）、通知栏「停止」动作、面板「打断」、语音“停”、无障碍 `TYPE_TOUCH_INTERACTION_START` 检测用户在 Agent 执行时直接接管（HUD 面板展开时不误判为用户接管），动作执行窗口内自动抑制自身手势触发。
- **安全门（`LiveSafety`）**：本地确定性拦截，不依赖模型自觉。发送消息、付款、转账、删除、卸载、发布、授权、退出登录、重置等不可逆动作（含「确定/OK」类通用按钮 + 风险上下文、回车提交风险）自动弹出确认条并等待 30 秒（超时自动取消）；OpenCode 的错误/取消不会绕过。`LiveAgentConfig.MODE_GUIDE` 禁止所有控制命令只保留 say/标注/ask/done；敏感包（银行、支付钱包、密码管理器、验证器、交易所等）强制只讲解不操作；`FLAG_SECURE` 黑屏帧自动跳过视觉输入并只依赖无障碍树。
- **演示与开关**：默认操控 + 注释 + 主动陪伴，默认不显示思考；讲解模式、思考展示、注释、主动陪伴、语音回复、HUD 位置与偏好都持久化在 `prism_live_agent`；实时会话结束后以 `【实时】…` 标题写入聊天列表（`ConversationDb` 事件：user / assistant / tool_call / tool_result），可继续查看。
- **隐私**：屏幕 JPEG、无障碍树与录音仅用于当前会话，不写入磁盘；结束实时、锁屏或关闭服务时停止截图循环（兼容路径同时释放 MediaProjection / VirtualDisplay / ImageReader）并清空内存帧。
- **条目详情弹窗**：`AgendaDetailSheet`，点击通知 / 报告 / 日程 / 其他 Agent surface 从底部弹出
  - 普通条目显示类型、日期时间、标题、完整内容；通知底部按钮为「知道了」；日程没有操作按钮
  - 报告 / 回复用 `MarkdownRenderer` 渲染 Markdown 正文，底部按钮为「归档」；归档后弹窗关闭并从首页移除
  - 其他 Agent surface 用 `AgentSurfaceRenderer` 内联渲染并可交互
  - 没有右上角关闭按钮；支持从顶部向下滑动、点遮罩、返回键或底部按钮关闭
- **全屏应用列表**
  - 在首页左右滑动，或从屏幕最左 / 最右 48dp 边缘条上下滑动即可展开
  - 边缘上滑展开时字母索引出现在对应一侧（左边缘 → 左侧，右边缘 → 右侧），同一根手指沿边缘继续上下滑动即可按字母滚动列表
  - 应用列表只显示有应用的分组标题（没有应用的开头字母不显示标题行）
  - 字母索引行距 22dp，只列出实际存在应用的分组字母；整条索引不占满全高，高度贴合字母数量，底边固定在距底部 1/8 处向上排列
  - 列表项 / 搜索项左右边距 12dp，字母索引侧保留 72dp 空间
  - 在列表内容上左右滑动或按返回键关闭

## 代码架构

- `MainActivity`：生命周期、系统栏 / insets、权限审计、通知 / 日程 / 表面数据监听、聊天 / 待办等内部页面、应用索引、任务会话页、全屏 surface / HTML 页
- `AgendaFeed`：把待办、日程、通知、报告、Agent surface 合并成按天排序的首页数据
- `AgendaHomeView`：首页 RecyclerView、日期 / 条目布局、吸顶表头、顶部磨砂带、议程快照采样与横向滑动手势
- `HomeDrawer`：底部磨砂 peek、上滑 / 下滑手势、聊天列表抽屉、四个顶部快捷按钮与语音 mic
- `DrawerBlurView`：把采样到的议程快照用 `RenderEffect` 高斯模糊直接绘制，供顶部磨砂带与抽屉复用
- `AgendaDetailSheet`：底部详情弹窗（普通条目 / Markdown 报告 / 交互 surface），支持下滑关闭
- `MiniApps`：抽屉快捷按钮对应的内部页面（RAG 记忆、主动偏好设置、设置、报告 / 通知归档）
- `ProviderSettingsActivity` / `ProviderServer` / `ProviderStore` / `ProviderEngine` / `ProviderClient` + `assets/provider/*`：从哔哔姬手机端原样移植的 Provider 实现与 UI（本地回环 HTTP 服务 + WebView 设置页 + 多协议模型客户端）
- `AgentRuntime` / `AgentRun` / `AgentChatController` / `AgentBackgroundService`：后台 Agent 运行与对话页
- `AgentLauncherOverlay` / `AgentOverlayActivity`：全局悬浮球（点击进入实时接管，长按打开快捷对话）与非全屏浮动对话层（独立透明 Activity，圆角卡片尺寸按窗口可见区域计算，键盘弹出时自动上移并收窄）
- **实时接管栈**：`LiveStartActivity`（无感启动 / Key / 麦克风入口）、`LiveSessionService`（`specialUse|microphone` 前台服务，兼容 `mediaProjection`）、`LiveAgentSession`（实时主循环、状态机、自动续行、转写镜像）、`LiveModelClient`（Gemini SSE 流式 + 旧版 OpenCode Go Responses WebSocket / Anthropic SSE 回退）、`LiveScreenSource`（无障碍截图内存帧流（默认，无系统弹窗）/ VirtualDisplay 兼容路径 + 代数栅栏）、`LiveDsl`（流式行式动作）、`LiveSafety`（本地风险门与敏感包）、`LiveAnnotationOverlay`（透明标注层）、`LiveThoughtOverlay`（可选屏幕思考打字字幕）、`LiveHudOverlay`（胶囊 + 展开面板）、`LiveVoiceEngine` / `LiveTts`（连续语音 / 可选播报）、`LiveAgentConfig`（独立的 Live Provider 配置解析、Gemini 模型预设/自定义 ID）
- **对话流架构（前后端分离）**：`ConversationDb`（`ai_conversations.db`）是 AI 对话的唯一数据源，包含 `conversations` / `messages` / `events` / `tool_calls` / `surfaces` 表。后端循环（`AgentRun` 主对话、`NotificationAnalyzer` 通知分析等）在后台运行，把元数据、消息、事件、工具调用及结果写入数据库（旧 `agent_runs/*.json` 自动迁移）；前端 `AgentChatController` 只订阅数据库变化并从 `events` / `messages` 表渲染对话消息，不再直接接收引擎事件。所有前端数据（报告 / 回复 / 提问 / 确认 / 表单 / HTML 等 surface）都只能由对话中的工具调用产生，`tool_calls` 记录 `surface_id`、`surfaces` 表保存由该工具调用生成的前端数据；Agent 的普通纯文本不会自动生成首页回复，首页时间流只展示工具调用产出的报告 / 回复与互动
- **通知分析只读**：`NotificationAnalyzer` 只更新通知报告 / 摘要 / 建议，不再自动创建待办、提醒，也不自动写入长期记忆或偏好；是否处理完全由用户决定
- `MiniAppStore`、`NotificationCenter`、`NotificationInsights`、`NotificationAnalyzer`、`AgentSurfaceStore`、`ProactiveEngine`：本地数据与后台分析
- `AgentToolbox` 及 `Agent*Toolbox`：Agent 工具集

旧版首页（通知卡片、周条、时间轴、旧的全屏报告页、旧报告归档页、perceive/wish 动画等）的代码与资源已删除。

## 构建 / 安装

```powershell
cd D:\Dev\Prism-Dive
.\gradlew.bat assembleDebug
C:\Programs\AndroidSDK\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

APK：`app/build/outputs/apk/debug/app-debug.apk`

## 壁纸

`SolidWallpaper` 只在 `wallpaper_version` 变化时设置一次纯色系统壁纸；`LockWallpaper` 只在 `lock_wallpaper_version` 变化时清除独立锁屏壁纸。改颜色改 `res/values/colors.xml` 的 `cream` 并提升对应版本号。

## 锁屏行为

锁屏不再停止 / 暂停任何对话任务；只有屏幕控制类工具在锁屏时返回 `screen_locked` 失败结果，对话继续。`AgentBackgroundService` 用前台服务和 partial wakelock 保持运行中的任务。

## 字体

`Fonts` 统一使用 Alibaba PuHuiTi（`res/font/alibaba_puhuiti*.ttf`）；日期数字使用系统 `sans-serif-black`。
