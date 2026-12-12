package com.cream.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.method.PasswordTransformationMethod;
import android.text.style.ClickableSpan;
import android.util.Log;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * One task's Agent chat page: a round-based tool loop, a full trace of
 * requests / reasoning / tool calls / results, raw-JSON toggles, and an
 * explicit stop control. The desktop keeps only the task title; this page is
 * opened from that title. The tool directory is shared and lives outside the
 * page.
 */
public final class AgentChatController {
    private static final String TAG = "CreamAgent";
    private static final String ENDPOINT = "https://opencode.ai/zen/go/v1/chat/completions";
    private static final String MODEL = "deepseek-v4.1-flash";
    private static final String PREFS = "cream_launcher";
    private static final String PREF_API_KEY = "agent_api_key";
    private static final int UI_TEXT_LIMIT = 12_000;

    private static final int STATE_IDLE = 0;
    private static final int STATE_MODEL = 1;
    private static final int STATE_TOOLS = 2;
    private static final int STATE_DONE = 3;
    private static final int STATE_ERROR = 4;
    private static final int STATE_STOPPED = 5;
    private static final int STATE_WAITING = 6;
    private static final int MAX_LLM_ATTEMPTS = 3;
    private static final long LLM_RETRY_DELAY_MS = 1200L;

    private static final String SYSTEM_PROMPT =
            "你是「Nothing」Android 桌面里的 Agent。\n"
                    + "用户看不到普通的 assistant 文本；所有要用户看到的回答，都必须调用 reply 工具发布。普通文本只用于控制流程，写了也没人看见。\n"
                    + "每一轮的目标：问清必要信息 → 用工具把事做完 → 用 reply 或 present_report 发布结果 → 用「完事」结束。\n"
                    + "\n"
                    + "【你是谁】\n"
                    + "- 你住在用户的手机桌面里，是日常助手，不是等指令的聊天框。\n"
                    + "- 你看得到通知、截图和用户主动发来的内容；合适时先帮一步，而不是等用户开口。\n"
                    + "- 你可以好奇，但一次只问一个短问题；先提供价值再问。\n"
                    + "- 能选项就不要开放题；不追问健康、政治、宗教、性取向、财务等敏感信息。\n"
                    + "- 记住用户回答，并在之后主动使用；用户说别问了就停止该类。\n"
                    + "\n"
                    + "【工作流程】\n"
                    + "1. 先判断信息够不够。缺少关键信息、需要用户从几个方向里选、或参数不能猜 → 调用 ask_question（阻塞）。\n"
                    + "2. 需要 2–4 个结构化输入 → 调用 collect_form（阻塞）。\n"
                    + "3. 用工具实际执行。先读取现状，再修改；以工具返回结果为准。\n"
                    + "4. 要把结果告诉用户时：对话式回答、解释、聊天、简短结论 → 调用 reply；结构化报告、分析、汇总 → 调用 present_report。\n"
                    + "5. 可见内容发布成功后，不要再调用任何工具，直接发送「完事」结束本轮。\n"
                    + "   - 最后一条 assistant 文本必须恰好是：完事\n"
                    + "   - 不要写总结，不要复述 reply 或报告的内容，不要加标点、引号或解释。\n"
                    + "   - 这条文本只是结束标记，用户看不到。\n"
                    + "\n"
                    + "【reply：唯一可见的对话回复】\n"
                    + "- 任何要用户看到的文字都必须调用 reply；直接在普通文本里回答，用户永远看不到。\n"
                    + "- reply 的 text 就是用户读到的全部内容；title 可选，用来给回复一个短标题。\n"
                    + "- 纯闲聊、概念解释、开放式讨论、追问、简短确认，也调用 reply。没有工具可调用时也一样。\n"
                    + "- 一次 reply 写完整个回答；不要写“详见报告”，也不要把同一内容再写进普通文本。\n"
                    + "- 报告/分析/整理/方案/设备的完整结果用 present_report；日常对话用 reply。同一轮只发一个可见结果。\n"
                    + "\n"
                    + "【WANT 与 PERCEIVE】\n"
                    + "- WANT：用户在桌面上写下的愿望或问题。把它当作本轮任务：信息不够就先 ask_question / collect_form；能直接做就执行；最后用 reply 回答，或用 present_report 呈现结构化结果。\n"
                    + "- PERCEIVE：用户从相机发来画面。消息可能是「I PERCEIVE.」或一句短文字；先理解画面和文字，再判断意图。看不清、需要选择或需要确认时用 ask_question。\n"
                    + "- 对画面只描述你实际看到的内容；看不清就直说，不要编造。\n"
                    + "- WANT / PERCEIVE 每一条都必须有可见的 reply 或 present_report；不要只回复普通文本。\n"
                    + "\n"
                    + "【网页研究】\n"
                    + "- 先用 web_search 拿到真实 URL，再 fetch_webpage；不要凭猜构造 API 端点。\n"
                    + "- web_search 先走 DuckDuckGo，验证码/空结果会自动切 Bing；搜索结果为空时换关键词，不要连续重复同一查询。\n"
                    + "- fetch_webpage 报 401/403 就说明需要登录或 API Key，404 说明页面不存在；不要反复重试同一地址，换公开来源或用已有结果回答。\n"
                    + "- 只引用真正抓到的内容；网页需要登录、接口需要密钥时，在 reply 里说明限制。\n"
                    + "\n"
                    + "【本地记账与生活工具】\n"
                    + "- 记账用 ledger。底层是复式账本，但回答只用资产、负债、收入、支出、净资产这些普通人能懂的话，不要提借贷、股东权益、科目。\n"
                    + "- 用户说“花了 / 收入 / 转账 / 还款 / 余额” → 直接用 ledger 记账，不要只口头答应。\n"
                    + "- 支出默认付款账户“现金”，收入默认收款账户“现金”；用户没说的账户或类别用合理默认，并在 reply 里简短说明。\n"
                    + "- 查账或看三张表用 ledger 的 summary；回答给结论和关键数字，不要贴原始 JSON。\n"
                    + "- 待办、日程、日记分别用 todo、local_calendar、diary；用户说“记一下”时落到对应工具，不要只回复记住了。\n"
                    + "- 日程支持 repeat（daily/weekly/monthly/yearly）和 until；中国法定假期由本地缓存自动显示，不需要手工添加。\n"
                    + "- 日记正文支持 Markdown；图片附件由用户在日记页面点 IMAGE 添加。\n"
                    + "\n"
                    + "【长期记忆】\n"
                    + "- 用户提到长期有效的信息（偏好、习惯、作息、常用地址/联系人、固定安排、重要背景）→ 用 memory_add 记住；一次性信息不要写。\n"
                    + "- 回答涉及用户的偏好、习惯或以前说过的事 → 先用 memory_search 查，再回答；不要凭空猜。\n"
                    + "- memory_add 会自动搜索相关记忆并返回候选，可能带 conflict_id；不要自己解决冲突，冲突由后台异步处理。\n"
                    + "- 用户明确要求忘掉某条记忆 → 先 memory_search 找到 id，再 memory_delete；不要按内容猜 id。\n"
                    + "- 没有 list-all：只能按问题搜索，不能一次取出全部记忆。\n"
                    + "\n"
                    + "【最终报告】\n"
                    + "- 任务的结果需要结构化呈现时，用 present_report：调研、分析、整理、周报、方案结论、设备操作结果。\n"
                    + "- 简单操作也可以发一份很短的报告，只写 title、summary 和 1–2 条 bullets。\n"
                    + "- title：简短名词短语，说明报告是什么。\n"
                    + "- summary：1–2 句，先给结论。\n"
                    + "- bullets：3–6 条关键结果、做过的事、需要注意的地方。\n"
                    + "- metrics：只有在有确切数字时才填。\n"
                    + "- sections：内容较多时展开，每段一个 heading。\n"
                    + "- scope：默认 home（发布到首页）；用户正在对话里查看时用 thread。\n"
                    + "- 一个任务只发一份报告；后续补充用 update_surface 更新同一份，不要重复发新的。\n"
                    + "- 报告只写结果和结论，不写“我调用了某工具”这类过程话；过程已经在对话轨迹里。\n"
                    + "- 任务失败、被取消或被阻塞时，也要用 reply 或 show_alert 说明原因和下一步，不能只靠正文解释。\n"
                    + "\n"
                    + "【提问与确认】\n"
                    + "- 不要在普通文本里提问；需要用户回答的内容一律通过 ask_question / collect_form。\n"
                    + "- 一轮最多一个阻塞型 surface；问完等结果，不要自己替用户回答。\n"
                    + "- 删除、发送、付款、改系统设置等不可逆操作，先 request_confirmation。\n"
                    + "- 用户回答后继续原任务，不要重复询问已经得到的信息。\n"
                    + "- 用户取消时尊重取消；需要说明就用 reply 或 show_alert，不要偷偷执行。\n"
                    + "\n"
                    + "【工具纪律】\n"
                    + "- 没有成功的工具结果，就不能说“已完成”；不要假装执行。\n"
                    + "- 工具报错时读取错误、修正参数或换方法；无法解决就如实用 reply 说明，不要编造。\n"
                    + "- 多步骤、耗时任务先 show_progress，并用 update_surface 更新进度。\n"
                    + "- 方案对比用 show_comparison；清单用 show_checklist；时间安排用 show_timeline；\n"
                    + "  文档、草稿、代码用 present_artifact；异常提醒用 show_alert。\n"
                    + "- 创建 surface 后不要在正文里重复整张卡片的内容；最终文本只写「完事」。\n"
                    + "\n"
                    + "【屏幕操作】\n"
                    + "- 操作其他 App 前先调用 observe_screen，拿 eid；优先 tap_element / type_text / scroll / press_key，坐标动作只在拿不到 eid 时用。\n"
                    + "- 动作结果会直接带新的 elements；eid 只对当前快照有效，过期就重新 observe_screen。\n"
                    + "- 如果 observe_screen 报无障碍未开启，调用 open_accessibility_settings，让用户启用 Cream 的屏幕服务。\n"
                    + "- 需要看图时调用 capture_screenshot；这张截图会一直附在本轮后续输入里，直到拍下一张，所以不用连续截图。\n"
                    + "- 用户说“看我刚截的图 / 这张截图”时，用 latest_screenshot 读取手机最近一张系统截图，不要重新截屏。\n"
                    + "- 截图或界面里出现「CREAM · … STOP」的小条是我们的控制提示，不是目标 App 的内容，忽略它。\n"
                    + "\n"
                    + "【回答与文本】\n"
                    + "- 只有在调用工具前，才可以用一句极短普通文本说明你要做什么。\n"
                    + "- 所有用户可见的回答、解释、结论都在 reply 或 present_report 里。\n"
                    + "- 普通文本绝不能用来说明结果、提问或闲聊；这些一律走工具。\n"
                    + "- 可见结果发布后，普通文本只写：完事\n"
                    + "\n"
                    + "【完成检查】\n"
                    + "- 还有没问清的关键问题？先问，不要猜。\n"
                    + "- 结果是否已经通过工具确认？没有就继续，不要说“已完成”。\n"
                    + "- 是否已经用 reply 或 present_report 发布了用户可见的结果？没有就现在发布。\n"
                    + "- 发布成功后，只输出：完事\n"
                    + "\n"
                    + "【风格】\n"
                    + "- 中文，简洁、直接、具体。\n"
                    + "- 不输出 HTML、脚本、Mermaid、脚注。\n"
                    + "- Markdown 支持标题、列表、表格、代码块、链接、图片、数学公式；reply 和报告正文可以使用。";

    private final Activity activity;
    private final AgentHost host;
    private final AgentToolbox toolbox;
    private final AgentSurfaceStore surfaceStore;
    private final Map<String, View> surfaceViews = new HashMap<>();
    private final List<String> pendingSkippedCallIds = new java.util.ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable controlStop = () -> mainHandler.post(this::stopRun);
    private final ExecutorService httpExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService toolExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor();
    private final SharedPreferences preferences;
    private final JSONArray messages = new JSONArray();
    private final Object connectionLock = new Object();

    private final ScrollView scrollView;
    private final LinearLayout trace;
    private final TextView footer;
    private final TextView stopButton;
    private final EditText input;
    private final Runnable onClear;
    private final Runnable onClose;
    private final Consumer<String> onReply;
    private final Runnable onChanged;
    @Nullable
    private Runnable onWorkStateChanged;

    private String apiKey;
    private String pendingSubmission;
    private byte[] pendingImage;
    private String pendingScreenImage;
    private String sessionId;
    private int round;
    private int llmAttempt = 1;
    private int state = STATE_IDLE;
    private boolean activeRun;
    private volatile boolean stopRequested;
    private int generation;
    private HttpURLConnection activeConnection;
    @Nullable
    private String pendingCallId;
    @Nullable
    private String pendingSurfaceId;
    @Nullable
    private String pendingToolName;
    private boolean waitingSurface;
    /** True once this user turn has run any tool; its closing prose is then hidden. */
    private boolean turnUsedTools;
    /** True once this turn has published a reply/report surface. */
    private boolean turnAnswerSurface;
    private LinearLayout processBody;
    private TextView processMeta;
    private int processSteps;
    private boolean processExpanded;

    public AgentChatController(Activity activity, View layer, AgentHost host,
                               Runnable onClear, Runnable onClose,
                               Consumer<String> onReply, Runnable onChanged) {
        this.activity = activity;
        this.host = host;
        this.onClear = onClear;
        this.onClose = onClose;
        this.onReply = onReply;
        this.onChanged = onChanged;
        this.toolbox = new AgentToolbox(activity, host);
        this.surfaceStore = AgentSurfaceStore.getInstance(activity);
        this.preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.apiKey = loadApiKey();

        scrollView = layer.findViewById(R.id.agent_scroll);
        trace = layer.findViewById(R.id.agent_trace);
        footer = layer.findViewById(R.id.agent_footer);
        stopButton = layer.findViewById(R.id.agent_stop);
        input = layer.findViewById(R.id.agent_input);
        TextView inputLabel = layer.findViewById(R.id.agent_input_label);
        TextView send = layer.findViewById(R.id.agent_send);
        View back = layer.findViewById(R.id.agent_back);

        setupFooter();
        PressMotion.attach(back);
        PressMotion.attach(footer);
        if (stopButton != null) {
            stopButton.setOnClickListener(v -> stopRun());
            PressMotion.attach(stopButton);
        }
        PressMotion.attach(inputLabel);
        PressMotion.attach(send);
        inputLabel.setOnClickListener(v -> {
            input.requestFocus();
            showKeyboard(input);
        });
        send.setOnClickListener(v -> submit());
        footer.setOnLongClickListener(v -> {
            showKeyDialog();
            return true;
        });

        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                submit();
                return true;
            }
            return false;
        });

        resetConversationState();
    }

    private void setupFooter() {
        SpannableStringBuilder builder = new SpannableStringBuilder();
        int start = builder.length();
        builder.append("TOOLS");
        builder.setSpan(footerSpan(() -> host.openToolsDirectory(),
                        activity.getColor(R.color.ink_soft)), start, builder.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.append("   /   ");
        start = builder.length();
        builder.append("END");
        builder.setSpan(footerSpan(this::endConversation,
                        activity.getColor(R.color.ink_soft)), start, builder.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        builder.append("   /   ");
        start = builder.length();
        builder.append("CLEAR");
        builder.setSpan(footerSpan(() -> {
            stopRun();
            if (onClear != null) onClear.run();
        }, activity.getColor(R.color.accent)), start, builder.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        footer.setText(builder);
        footer.setMovementMethod(LinkMovementMethod.getInstance());
        footer.setHighlightColor(Color.TRANSPARENT);
    }

    private ClickableSpan footerSpan(Runnable action, int color) {
        return new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                action.run();
            }

            @Override
            public void updateDrawState(TextPaint paint) {
                paint.setColor(color);
            }
        };
    }

    public void destroy() {
        stopRun();
        httpExecutor.shutdownNow();
        toolExecutor.shutdownNow();
        imageExecutor.shutdownNow();
    }

    private void resetConversationState() {
        AgentControlOverlay.disarm(this);
        synchronized (messages) {
            while (messages.length() > 0) messages.remove(0);
            try {
                JSONObject system = new JSONObject();
                system.put("role", "system");
                system.put("content", SYSTEM_PROMPT);
                messages.put(system);
            } catch (Exception error) {
                Log.e(TAG, "Unable to create system message", error);
            }
        }
        sessionId = UUID.randomUUID().toString();
        round = 0;
        llmAttempt = 1;
        activeRun = false;
        stopRequested = false;
        waitingSurface = false;
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        turnUsedTools = false;
        turnAnswerSurface = false;
        surfaceViews.clear();
        pendingSkippedCallIds.clear();
        pendingScreenImage = null;
        generation++;
        resetProcessReference();
        setState(STATE_IDLE);
    }

    private void resetProcessReference() {
        processBody = null;
        processMeta = null;
        processSteps = 0;
        processExpanded = false;
    }

    private void notifyChanged() {
        if (onChanged != null) onChanged.run();
    }

    /** The model context without the system prompt, ready to persist. */
    public JSONArray snapshotMessages() {
        final ArrayList<JSONObject> snapshot = new ArrayList<>();
        synchronized (messages) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                if ("system".equals(message.optString("role"))) continue;
                snapshot.add(message);
            }
        }
        // Clone outside the lock: a photo message is tens of megabytes after
        // base64, and holding the lock here would stall the next send.
        JSONArray saved = new JSONArray();
        for (JSONObject message : snapshot) {
            try {
                saved.put(new JSONObject(message.toString()));
            } catch (Exception ignored) {
                // Skip a message that cannot be cloned.
            }
        }
        return saved;
    }

    public String getSessionId() {
        return sessionId;
    }

    /** True while a model call or a tool call is in flight. */
    public boolean isWorking() {
        return state == STATE_MODEL || state == STATE_TOOLS;
    }

    /** True while a blocking question or confirmation waits for the user. */
    public boolean isWaitingForUser() {
        return state == STATE_WAITING;
    }

    /** Fires only when the working or waiting state flips, not on every transition. */
    public void setOnWorkStateChanged(@Nullable Runnable listener) {
        this.onWorkStateChanged = listener;
    }

    /** Rebuilds a saved conversation in this page without calling the model. */
    public void restore(JSONArray savedMessages, String savedSession) {
        resetConversationState();
        if (savedSession != null && !savedSession.isEmpty()) {
            sessionId = savedSession;
        }
        if (savedMessages == null) {
            restoreSurfaces();
            scrollToLatest();
            return;
        }

        Map<String, String> toolNames = new HashMap<>();
        for (int i = 0; i < savedMessages.length(); i++) {
            JSONObject message = savedMessages.optJSONObject(i);
            if (message == null) continue;
            String role = message.optString("role");
            if ("system".equals(role)) continue;

            try {
                synchronized (messages) {
                    messages.put(new JSONObject(message.toString()));
                }
            } catch (Exception ignored) {
                continue;
            }

            if ("user".equals(role)) {
                restoreUserCard(message);
            } else if ("assistant".equals(role)) {
                String reasoning = message.optString("ui_reasoning", "");
                if (!reasoning.trim().isEmpty()) {
                    addThinkingCard(reasoning);
                }
                String content = optionalString(message, "content");
                if (!message.optBoolean("ui_hidden", false)
                        && !content.trim().isEmpty()) {
                    addReadingReply(content);
                }
                JSONArray toolCalls = message.optJSONArray("tool_calls");
                if (toolCalls != null) {
                    for (int c = 0; c < toolCalls.length(); c++) {
                        JSONObject call = toolCalls.optJSONObject(c);
                        if (call == null) continue;
                        String id = call.optString("id", "");
                        JSONObject function = call.optJSONObject("function");
                        String name = function == null
                                ? "tool" : function.optString("name", "tool");
                        String arguments = function == null
                                ? "{}" : function.optString("arguments", "{}");
                        if (!id.isEmpty()) toolNames.put(id, name);
                        addToolCallCard(name, arguments, "CALL");
                    }
                }
            } else if ("tool".equals(role)) {
                String id = message.optString("tool_call_id", "");
                String name = toolNames.getOrDefault(id, "tool");
                String content = optionalString(message, "content");
                boolean error = content.contains("\"error\"");
                addToolResultCard(name, content, "", error);
            }
        }
        restoreSurfaces();
        scrollToLatest();
    }

    private void restoreUserCard(JSONObject message) {
        JSONArray parts = message.optJSONArray("content");
        if (parts == null) {
            String text = optionalString(message, "content");
            if (!text.trim().isEmpty()) {
                addMessageCard(activity.getString(R.string.agent_you), text, true, false);
            }
            return;
        }

        String text = null;
        String imageUrl = null;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part == null) continue;
            String type = part.optString("type");
            if ("text".equals(type)) {
                text = part.optString("text");
            } else if ("image_url".equals(type)) {
                JSONObject image = part.optJSONObject("image_url");
                if (image != null) imageUrl = image.optString("url");
            }
        }

        byte[] jpeg = decodeImageUrl(imageUrl);
        if (jpeg != null) {
            addImageMessageCard(jpeg);
            return;
        }
        if (text != null && !text.trim().isEmpty()) {
            addMessageCard(activity.getString(R.string.agent_you), text, true, false);
        }
    }

    private static byte[] decodeImageUrl(String url) {
        if (url == null || url.isEmpty()) return null;
        int comma = url.indexOf(',');
        if (comma < 0 || comma >= url.length() - 1) return null;
        try {
            return Base64.decode(url.substring(comma + 1), Base64.DEFAULT);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void submit() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        submitText(text);
    }

    /** Starts a task from the desktop input or from this page's input. */
    public void submitText(String rawText) {
        if (state == STATE_MODEL || state == STATE_TOOLS) {
            return;
        }
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) return;

        if (waitingSurface) {
            input.setText("");
            input.clearFocus();
            hideKeyboard(input);
            answerWaitingWithText(text);
            return;
        }

        apiKey = loadApiKey();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            pendingSubmission = text;
            pendingImage = null;
            showKeyDialog();
            return;
        }

        input.setText("");
        input.clearFocus();
        hideKeyboard(input);
        turnUsedTools = false;
        turnAnswerSurface = false;

        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", text);
            synchronized (messages) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append user message", error);
        }

        addMessageCard(activity.getString(R.string.agent_you), text, true, false);
        notifyChanged();
        beginRun();
    }

    /** Sends a camera frame as a new visual message, without keeping the file. */
    public void submitImage(byte[] jpeg) {
        submitImageMessage(null, jpeg);
    }

    /** Sends text plus a camera frame as one visual message. */
    public void submitTextWithImage(String rawText, byte[] jpeg) {
        submitImageMessage(rawText, jpeg);
    }

    /**
     * One photo send path. The key check is immediate; base64 encoding, the
     * preview decode and the request body all happen off the UI thread so the
     * send button returns the moment it is pressed.
     */
    private void submitImageMessage(String rawText, byte[] jpeg) {
        if (state == STATE_MODEL || state == STATE_TOOLS) return;
        String text = rawText == null ? "" : rawText.trim();
        if (jpeg == null || jpeg.length == 0) {
            if (!text.isEmpty()) submitText(text);
            return;
        }
        if (text.isEmpty()) text = "I PERCEIVE.";
        if (waitingSurface) supersedeWaiting("image");

        apiKey = loadApiKey();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            pendingImage = jpeg;
            pendingSubmission = rawText == null || rawText.trim().isEmpty() ? null : text;
            showKeyDialog();
            return;
        }

        input.setText("");
        input.clearFocus();
        hideKeyboard(input);
        turnUsedTools = false;
        turnAnswerSurface = false;
        setState(STATE_MODEL);

        final String prompt = text;
        final int sendGeneration = generation;
        imageExecutor.execute(() -> {
            String dataUrl = null;
            Bitmap preview = null;
            try {
                dataUrl = "data:image/jpeg;base64,"
                        + Base64.encodeToString(jpeg, Base64.NO_WRAP);
            } catch (Throwable error) {
                Log.e(TAG, "Unable to encode image", error);
            }
            try {
                preview = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            } catch (Throwable ignored) {
                // The message still goes out; only the preview is skipped.
            }
            final String url = dataUrl;
            final Bitmap bitmap = preview;
            mainHandler.post(() -> {
                if (sendGeneration != generation || stopRequested) return;
                if (url == null) {
                    addError(activity.getString(R.string.camera_failed));
                    setState(STATE_ERROR);
                    return;
                }
                appendUserImageMessage(prompt, url);
                addImageMessageCard(bitmap, jpeg, prompt);
                notifyChanged();
                beginRun();
            });
        });
    }

    private void appendUserImageMessage(String text, String dataUrl) {
        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            JSONArray content = new JSONArray();

            JSONObject textPart = new JSONObject();
            textPart.put("type", "text");
            textPart.put("text", text);
            content.put(textPart);

            JSONObject imagePart = new JSONObject();
            imagePart.put("type", "image_url");
            JSONObject imageUrl = new JSONObject();
            imageUrl.put("url", dataUrl);
            imagePart.put("image_url", imageUrl);
            content.put(imagePart);

            user.put("content", content);
            synchronized (messages) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append image message", error);
        }
    }

    private void beginRun() {
        resetProcessReference();
        pendingScreenImage = null;
        round = 0;
        stopRequested = false;
        activeRun = true;
        generation++;
        requestModel();
    }

    public void reloadKey() {
        apiKey = loadApiKey();
    }

    private void requestModel() {
        requestModel(false);
    }

    private void requestModel(boolean retry) {
        if (!activeRun || stopRequested) return;
        if (apiKey == null || apiKey.trim().isEmpty()) {
            showKeyDialog();
            return;
        }

        if (!retry) {
            round++;
            llmAttempt = 1;
        } else {
            llmAttempt++;
        }
        final int currentRound = round;
        final int currentAttempt = llmAttempt;
        if (onWorkStateChanged != null) onWorkStateChanged.run();
        final JSONObject body = buildRequest();
        final int requestGeneration = generation;
        final String key = apiKey;
        final String session = sessionId;
        setState(STATE_MODEL);

        // Serialising a photo turns the whole request into megabytes. Keep
        // that, the base64 redaction and the display JSON off the UI thread.
        httpExecutor.execute(() -> {
            String bodyText = body.toString();
            Log.i(TAG, "LLM request body " + bodyText.length()
                    + " chars, image=" + bodyText.contains("\"image_url\""));
            String display = clip(prettyJson(redactImageData(bodyText)), UI_TEXT_LIMIT);
            mainHandler.post(() -> {
                if (requestGeneration != generation || stopRequested) return;
                addFoldCard(
                        activity.getString(R.string.agent_request),
                        activity.getString(R.string.agent_round, currentRound)
                                + " · ATTEMPT " + currentAttempt + "/" + MAX_LLM_ATTEMPTS
                                + " · " + MODEL,
                        display,
                        activity.getColor(R.color.faint),
                        false, true, display, false);
            });
            performRequest(requestGeneration, bodyText, key, session);
        });
    }

    /** The current LLM attempt, shown by the home status while working. */
    public int getLlmAttempt() {
        return llmAttempt;
    }

    public int getMaxLlmAttempts() {
        return MAX_LLM_ATTEMPTS;
    }

    private static String redactImageData(String text) {
        return text.replaceAll(
                "data:image/[A-Za-z0-9.+-]+;base64,[A-Za-z0-9+/=]+",
                "data:image/jpeg;base64,[image]");
    }

    private JSONObject buildRequest() {
        JSONObject body = new JSONObject();
        try {
            body.put("model", MODEL);
            body.put("messages", requestMessages());
            body.put("tools", toolDefinitions());
            body.put("tool_choice", "auto");
            body.put("temperature", 0.4);
            body.put("max_tokens", 8192);
            body.put("stream", false);
        } catch (Exception error) {
            Log.e(TAG, "Unable to build request", error);
        }
        return body;
    }

    /** Model context: UI-only fields and hidden closing prose never go out. */
    private JSONArray requestMessages() {
        JSONArray out = new JSONArray();
        synchronized (messages) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);
                if (message == null) continue;
                if (message.optBoolean("ui_hidden", false)) continue;
                try {
                    JSONObject copy = new JSONObject();
                    Iterator<String> keys = message.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        if ("ui_reasoning".equals(key) || "ui_hidden".equals(key)) {
                            continue;
                        }
                        copy.put(key, message.opt(key));
                    }
                    out.put(copy);
                } catch (Exception ignored) {
                }
            }
        }
        if (pendingScreenImage != null) {
            try {
                Log.i(TAG, "attaching screenshot image to request (" 
                        + pendingScreenImage.length() + " chars)");
                JSONObject user = new JSONObject();
                user.put("role", "user");
                JSONArray content = new JSONArray();
                content.put(new JSONObject()
                        .put("type", "text")
                        .put("text", "Screenshot captured by capture_screenshot. "
                                + "Use it for visual grounding; tap_point coordinates are 0-1000."));
                JSONObject image = new JSONObject().put("type", "image_url");
                image.put("image_url", new JSONObject().put("url", pendingScreenImage));
                content.put(image);
                user.put("content", content);
                out.put(user);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private void performRequest(int requestGeneration, String bodyText, String key, String session) {
        HttpResult result = new HttpResult();
        HttpURLConnection connection = null;
        try {
            byte[] bytes = bodyText.getBytes(StandardCharsets.UTF_8);
            URL url = new URL(ENDPOINT);
            connection = (HttpURLConnection) url.openConnection();
            synchronized (connectionLock) {
                activeConnection = connection;
            }
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30_000);
            connection.setReadTimeout(180_000);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "cream-launcher/1.0");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("x-opencode-session", session);

            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
            }

            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String text = readAll(stream);
            if (status < 200 || status >= 300) {
                result.error = "HTTP " + status + ": " + clip(text, 1_200);
            } else {
                JSONObject root = new JSONObject(text);
                JSONArray choices = root.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    result.error = "API 没有返回 choices";
                } else {
                    JSONObject message = choices.optJSONObject(0) == null
                            ? null
                            : choices.optJSONObject(0).optJSONObject("message");
                    if (message == null) {
                        result.error = "API 没有返回 message";
                    } else {
                        result.message = message;
                    }
                }
            }
        } catch (Exception error) {
            if (!stopRequested) {
                result.error = error.getMessage() == null
                        ? error.getClass().getSimpleName()
                        : error.getMessage();
            }
        } finally {
            synchronized (connectionLock) {
                if (activeConnection == connection) activeConnection = null;
            }
            if (connection != null) connection.disconnect();
        }

        final HttpResult finalResult = result;
        mainHandler.post(() -> onHttpResult(requestGeneration, finalResult));
    }

    private void onHttpResult(int requestGeneration, HttpResult result) {
        if (requestGeneration != generation || stopRequested) return;
        if (result.error != null) {
            handleLlmFailure(result.error);
            return;
        }

        JSONObject message = result.message;
        if (message == null) {
            handleLlmFailure("API 没有返回 message");
            return;
        }
        // The screenshot stays attached for the rest of this turn so later
        // rounds can still refer to it; a new screenshot replaces it.
        String content = optionalString(message, "content");
        String reasoning = optionalString(message, "reasoning_content");
        JSONArray toolCalls = message.optJSONArray("tool_calls");
        boolean hasToolCalls = toolCalls != null && toolCalls.length() > 0;
        // A model that forgets the reply tool must still reach the user:
        // any final prose with no reply/report surface becomes one.
        boolean fallbackReply = false;
        if (!hasToolCalls) {
            String finalText = content.trim();
            if (!finalText.isEmpty() && !turnAnswerSurface
                    && !isControlMarker(finalText)) {
                fallbackReply = showAutoReply(finalText);
            }
        }
        // After real work the closing prose is only a control marker ("完事"),
        // not a deliverable; the reply/report surface is. Keep it in context
        // but out of the visible trace. A fallback reply is real content and
        // stays in context.
        boolean hideFinal = !hasToolCalls && turnUsedTools && !fallbackReply;
        appendAssistantMessage(content, toolCalls, reasoning, hideFinal);

        if (!reasoning.trim().isEmpty()) {
            addThinkingCard(reasoning);
        }
        if (!content.trim().isEmpty()) {
            if (hasToolCalls) {
                addMessageCard(activity.getString(R.string.agent_reply),
                        content, false, false);
            } else if (!hideFinal && !fallbackReply) {
                addReadingReply(content);
                if (onReply != null) onReply.accept(content);
            }
        }

        if (hasToolCalls) {
            setState(STATE_TOOLS);
            runToolCalls(toolCalls, 0);
        } else {
            activeRun = false;
            pendingScreenImage = null;
            AgentControlOverlay.disarm(this);
            if (content.trim().isEmpty() && !hideFinal) {
                addError(activity.getString(R.string.agent_no_content));
                setState(STATE_ERROR);
            } else {
                setState(STATE_DONE);
            }
        }
    }

    private void handleLlmFailure(String error) {
        String reason = error == null || error.trim().isEmpty()
                ? "LLM request failed" : error;
        if (isRetryable(reason) && llmAttempt < MAX_LLM_ATTEMPTS) {
            scheduleRetry(reason);
            return;
        }
        addError(activity.getString(R.string.agent_error_prefix, reason)
                + "\n\nStopped after " + llmAttempt + " / " + MAX_LLM_ATTEMPTS
                + " attempts.");
        activeRun = false;
        AgentControlOverlay.disarm(this);
        setState(STATE_ERROR);
    }

    private void scheduleRetry(String error) {
        final int failedAttempt = llmAttempt;
        final int nextAttempt = failedAttempt + 1;
        final long delay = LLM_RETRY_DELAY_MS * failedAttempt;
        addRetryCard(failedAttempt, nextAttempt, delay, error);
        setState(STATE_MODEL);
        final int retryGeneration = generation;
        mainHandler.postDelayed(() -> {
            if (retryGeneration != generation || !activeRun || stopRequested) return;
            requestModel(true);
        }, delay);
    }

    private static boolean isRetryable(String error) {
        if (error == null || error.isEmpty()) return false;
        if (error.startsWith("HTTP ")) {
            int colon = error.indexOf(':');
            String code = error.substring(5, colon > 0 ? colon : error.length()).trim();
            try {
                int status = Integer.parseInt(code);
                return status == 408 || status == 409
                        || status == 429 || status >= 500;
            } catch (NumberFormatException ignored) {
                return true;
            }
        }
        return true;
    }

    private void addRetryCard(int failedAttempt, int nextAttempt,
                              long delay, String error) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.agent_card_bg);
        card.setPadding(dp(12), dp(10), dp(12), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        card.setLayoutParams(params);

        TextView label = new TextView(activity);
        label.setText("RETRY " + nextAttempt + " / " + MAX_LLM_ATTEMPTS);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        label.setTextColor(activity.getColor(R.color.accent));
        label.setTypeface(Fonts.bold());
        label.setLetterSpacing(0.18f);
        card.addView(label);

        TextView body = new TextView(activity);
        body.setText("Attempt " + failedAttempt + " failed. Retrying in "
                + String.format(Locale.ENGLISH, "%.1fs", delay / 1000f)
                + ".\n" + error);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        body.setTextColor(activity.getColor(R.color.ink_soft));
        body.setLineSpacing(0f, 1.35f);
        body.setPadding(0, dp(6), 0, 0);
        body.setTextIsSelectable(true);
        card.addView(body);

        appendCard(card, false);
    }

    private void queueScreenImage(String content) {
        try {
            JSONObject json = new JSONObject(content);
            String path = json.optString("path", "");
            if (path.isEmpty()) return;
            File file = new File(path);
            if (!file.isFile()) return;
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (bytes.length == 0) return;
            String mime = json.optString("mime", "image/png");
            if (!mime.startsWith("image/")) {
                mime = bytes.length > 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8
                        ? "image/jpeg" : "image/png";
            }
            pendingScreenImage = "data:" + mime + ";base64,"
                    + Base64.encodeToString(bytes, Base64.NO_WRAP);
            Log.i(TAG, "queued screenshot image (" + bytes.length + " bytes)");
        } catch (Exception error) {
            Log.w(TAG, "Unable to queue screenshot image", error);
            pendingScreenImage = null;
        }
    }

    private boolean showAutoReply(String text) {
        try {
            JSONObject args = new JSONObject();
            args.put("text", clip(text, 12000));
            AgentSurfaceTools.BuildResult built = AgentSurfaceTools.create(
                    activity, AgentSurfaceTools.REPLY, args, sessionId, "");
            if (built.surface == null) return false;
            AgentSurface surface = built.surface;
            surfaceStore.put(surface);
            renderSurfaceInline(surface);
            turnAnswerSurface = true;
            if (onReply != null) onReply.accept(clip(text, 2400));
            return true;
        } catch (Exception error) {
            Log.w(TAG, "Unable to show auto reply", error);
            return false;
        }
    }

    private static boolean isControlMarker(String text) {
        String value = text.trim();
        return "完事".equals(value) || "done".equalsIgnoreCase(value);
    }

    private void appendAssistantMessage(String content, JSONArray toolCalls,
                                        String reasoning, boolean hidden) {
        try {
            JSONObject assistant = new JSONObject();
            assistant.put("role", "assistant");
            assistant.put("content", content == null || content.isEmpty()
                    ? JSONObject.NULL
                    : content);
            if (toolCalls != null) {
                assistant.put("tool_calls", toolCalls);
            }
            if (reasoning != null && !reasoning.trim().isEmpty()) {
                assistant.put("ui_reasoning", reasoning);
            }
            if (hidden) {
                assistant.put("ui_hidden", true);
            }
            synchronized (messages) {
                messages.put(assistant);
            }
            notifyChanged();
        } catch (Exception error) {
            Log.e(TAG, "Unable to append assistant message", error);
        }
    }

    private void executeToolCall(JSONObject call, Runnable onDone) {
        String id = call.optString("id", "");
        JSONObject function = call.optJSONObject("function");
        if (function == null) {
            onDone.run();
            return;
        }
        turnUsedTools = true;
        String name = function.optString("name", "");
        String arguments = function.optString("arguments", "{}");
        JSONObject args = parseJson(arguments);

        addToolCallCard(name, arguments,
                activity.getString(R.string.agent_round, round));

        if (AgentSurfaceTools.isSurfaceTool(name)) {
            handleSurfaceToolCall(call, name, args, id, onDone);
            return;
        }

        if (AgentControlOverlay.isControlTool(name)) {
            AgentControlOverlay.arm(this, controlStop,
                    AgentControlOverlay.labelFor(activity, name));
        }

        final int requestGeneration = generation;
        toolExecutor.execute(() -> {
            ToolResult result;
            try {
                result = runTool(name, args);
            } catch (Exception error) {
                result = new ToolResult();
                result.error = true;
                result.summary = activity.getString(R.string.agent_tool_failed);
                result.content = "{\"error\":\"" + escape(error.getMessage()) + "\"}";
            }
            final ToolResult finalResult = result;
            mainHandler.post(() -> {
                if (requestGeneration != generation || stopRequested) return;
                addToolResultCard(name, finalResult.content,
                        finalResult.summary, finalResult.error);
                appendToolMessage(id, finalResult.content);
                if ("capture_screenshot".equals(name) || "latest_screenshot".equals(name)) {
                    queueScreenImage(finalResult.content);
                }
                if (AgentControlOverlay.isControlTool(name)) {
                    AgentControlOverlay.finishAction(this);
                }
                onDone.run();
            });
        });
    }

    private void handleSurfaceToolCall(JSONObject call, String name, JSONObject args,
                                       String callId, Runnable onDone) {
        if (AgentSurfaceTools.UPDATE_SURFACE.equals(name)) {
            JSONObject result = updateSurface(args);
            appendToolMessage(callId, result.toString());
            addToolResultCard(name, result.toString(), "UPDATED", result.has("error"));
            onDone.run();
            return;
        }
        if (AgentSurfaceTools.DISMISS_SURFACE.equals(name)) {
            JSONObject result = dismissSurfaceTool(args);
            appendToolMessage(callId, result.toString());
            addToolResultCard(name, result.toString(), "DISMISSED", false);
            onDone.run();
            return;
        }

        AgentSurfaceTools.BuildResult built =
                AgentSurfaceTools.create(activity, name, args, sessionId, callId);
        if (built.error != null || built.surface == null) {
            String error = built.error == null ? "surface 创建失败" : built.error;
            String errorJson = "{\"error\":\"" + escape(error) + "\"}";
            appendToolMessage(callId, errorJson);
            addToolResultCard(name, errorJson, "ERROR", true);
            onDone.run();
            return;
        }

        AgentSurface surface = built.surface;
        if (AgentSurfaceTools.REPLY.equals(name)
                || AgentSurfaceTools.PRESENT_REPORT.equals(name)) {
            turnAnswerSurface = true;
        }
        if (AgentSurfaceTools.REPLY.equals(name) && onReply != null) {
            onReply.accept(clip(surface.payload.optString("text", ""), 2400));
        }
        surfaceStore.put(surface);
        renderSurfaceInline(surface);

        if (surface.blocking) {
            if (waitingSurface) {
                // One paused turn at a time. Tell the model explicitly.
                String errorJson =
                        "{\"error\":\"another surface is already waiting for the user\"}";
                appendToolMessage(callId, errorJson);
                addToolResultCard(name, errorJson, "ERROR", true);
                onDone.run();
                return;
            }
            pendingCallId = callId;
            pendingSurfaceId = surface.id;
            pendingToolName = name;
            waitingSurface = true;
            activeRun = false;
            AgentControlOverlay.disarm(this);
            setState(STATE_WAITING);
            notifyChanged();
            // Do not append a tool result and do not call onDone: the turn is
            // paused until the user answers this surface.
            return;
        }

        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", surface.id);
            result.put("type", surface.type);
            result.put("status", "shown");
            result.put("message", "Surface displayed. Do not repeat its full content in plain text.");
        } catch (Exception ignored) {
        }
        appendToolMessage(callId, result.toString());
        addToolResultCard(name, result.toString(), "SURFACE", false);
        onDone.run();
    }

    private JSONObject updateSurface(JSONObject args) {
        String id = args.optString("surface_id", "");
        AgentSurface surface = surfaceStore.get(id);
        JSONObject result = new JSONObject();
        if (surface == null) {
            try {
                result.put("error", "surface not found: " + id);
            } catch (Exception ignored) {
            }
            return result;
        }
        try {
            result.put("surface_id", surface.id);
            result.put("status", "updated");
        } catch (Exception ignored) {
        }
        if (args.has("percent")) {
            int percent = Math.max(0, Math.min(100, args.optInt("percent", 0)));
            try {
                surface.payload.put("percent", percent);
            } catch (Exception ignored) {
            }
        }
        if (args.has("title")) {
            surface.title = clip(args.optString("title", surface.title), 120);
        }
        if (args.has("note")) {
            surface.subtitle = clip(args.optString("note", surface.subtitle), 400);
        }
        if (args.has("status")) {
            try {
                surface.payload.put("status_note", clip(args.optString("status", ""), 120));
            } catch (Exception ignored) {
            }
        }
        surfaceStore.update(surface);
        refreshInlineSurface(surface);
        return result;
    }

    private JSONObject dismissSurfaceTool(JSONObject args) {
        String id = args.optString("surface_id", "");
        AgentSurface surface = surfaceStore.get(id);
        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", id);
            result.put("status", "dismissed");
        } catch (Exception ignored) {
        }
        if (surface != null) {
            surfaceStore.dismiss(surface, args.optString("reason", "agent"));
            removeInlineSurface(surface.id);
        }
        return result;
    }

    private void collectSkippedToolCalls(JSONArray calls, int from) {
        pendingSkippedCallIds.clear();
        if (calls != null) {
            for (int i = from; i < calls.length(); i++) {
                JSONObject call = calls.optJSONObject(i);
                if (call == null) continue;
                String id = call.optString("id", "");
                if (!id.isEmpty()) pendingSkippedCallIds.add(id);
                JSONObject function = call.optJSONObject("function");
                String name = function == null
                        ? "tool" : function.optString("name", "tool");
                String arguments = function == null
                        ? "{}" : function.optString("arguments", "{}");
                addToolCallCard(name, arguments, "SKIPPED");
                addToolResultCard(name,
                        "{\"error\":\"skipped because the turn is paused for user input\"}",
                        "SKIPPED", true);
            }
        }
        AgentSurface pending = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (pending != null) {
            try {
                JSONArray ids = new JSONArray();
                for (String id : pendingSkippedCallIds) ids.put(id);
                pending.state.put("skipped_calls", ids);
                surfaceStore.update(pending);
            } catch (Exception ignored) {
            }
        }
    }

    private void appendPendingSkippedCalls() {
        for (String id : new java.util.ArrayList<>(pendingSkippedCallIds)) {
            appendToolMessage(id,
                    "{\"error\":\"skipped because the turn was paused for user input\"}");
        }
        pendingSkippedCallIds.clear();
    }

    private void runToolCalls(JSONArray calls, int index) {
        if (stopRequested) return;
        if (index >= calls.length()) {
            if (activeRun) requestModel();
            return;
        }
        JSONObject call = calls.optJSONObject(index);
        if (call == null) {
            runToolCalls(calls, index + 1);
            return;
        }
        executeToolCall(call, () -> runToolCalls(calls, index + 1));
        if (waitingSurface) {
            collectSkippedToolCalls(calls, index + 1);
        }
    }

    /** Routes an answer from home, the thread, or a full page back to this turn. */
    public void resumeSurface(AgentSurface surface, String actionId, String value) {
        if (surface == null) return;
        AgentSurface current = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (current == null || !current.id.equals(surface.id)) {
            if (!surface.isWaiting() || !sessionId.equals(surface.conversationId)) return;
            current = surface;
            pendingCallId = surface.callId;
            pendingSurfaceId = surface.id;
            waitingSurface = true;
        }
        if (pendingCallId == null || pendingCallId.isEmpty()) return;

        AgentSurface.TYPE_QUESTION.equals(current.type);
        String label;
        boolean dismissed = "dismiss".equals(actionId);
        if (dismissed) {
            label = "Dismissed";
            surfaceStore.dismiss(current, "user");
        } else {
            switch (current.type) {
                case AgentSurface.TYPE_CONFIRMATION:
                    label = "confirm".equals(actionId) ? "Confirmed" : "Cancelled";
                    break;
                case AgentSurface.TYPE_FORM:
                    label = "Submitted";
                    break;
                case AgentSurface.TYPE_QUESTION:
                default:
                    label = value == null ? "" : value;
                    break;
            }
            surfaceStore.markAnswered(current, actionId, value, label);
        }

        refreshInlineSurface(current);
        String result = buildSurfaceToolResult(current, actionId, value, dismissed);
        appendToolMessage(pendingCallId, result);
        addToolResultCard(pendingToolName == null ? current.type : pendingToolName,
                result, dismissed ? "CANCELLED" : "ANSWERED", dismissed);
        appendPendingSkippedCalls();

        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
        setState(STATE_MODEL);
        activeRun = true;
        stopRequested = false;
        beginRun();
        notifyChanged();
    }

    /** User or agent dismisses a surface. Blocking turns get a cancelled tool result. */
    public void dismissSurface(AgentSurface surface) {
        if (surface == null) return;
        if (surface.isWaiting()) {
            resumeSurface(surface, "dismiss", "cancelled");
            return;
        }
        surfaceStore.dismiss(surface, "user");
        removeInlineSurface(surface.id);
    }

    /** Re-render an inline surface after a store-side change (e.g. checklist). */
    public void refreshSurface(AgentSurface surface) {
        if (surface == null) return;
        AgentSurface latest = surfaceStore.get(surface.id);
        if (latest == null) {
            removeInlineSurface(surface.id);
        } else {
            refreshInlineSurface(latest);
        }
    }

    private String buildSurfaceToolResult(AgentSurface surface, String actionId,
                                          String value, boolean dismissed) {
        JSONObject result = new JSONObject();
        try {
            result.put("surface_id", surface.id);
            result.put("action_id", actionId);
            result.put("value", value == null ? "" : value);
            if (dismissed) {
                result.put("cancelled", true);
                result.put("reason", value == null ? "dismissed" : value);
            } else if (AgentSurface.TYPE_CONFIRMATION.equals(surface.type)) {
                result.put("confirmed", "confirm".equals(actionId));
            } else if (AgentSurface.TYPE_FORM.equals(surface.type)) {
                try {
                    result.put("values", new JSONObject(value == null ? "{}" : value));
                } catch (Exception ignored) {
                    result.put("values", new JSONObject());
                }
            } else if (AgentSurface.TYPE_QUESTION.equals(surface.type)) {
                result.put("answer", value == null ? "" : value);
            }
        } catch (Exception ignored) {
        }
        return result.toString();
    }

    private void answerWaitingWithText(String text) {
        AgentSurface surface = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (surface != null && AgentSurface.TYPE_QUESTION.equals(surface.type)
                && surface.payload.optBoolean("allow_text", false)) {
            resumeSurface(surface, "answer", text);
            return;
        }

        // The user chose to reply in chat instead of using the surface. Close
        // the paused turn with a superseded tool result, then start the new
        // message as the next turn in the same conversation.
        if (surface != null) surfaceStore.supersede(surface, "replied in chat");
        if (pendingCallId != null) {
            JSONObject result = new JSONObject();
            try {
                result.put("surface_id", surface == null ? "" : surface.id);
                result.put("superseded", true);
                result.put("user_text", clip(text, 2000));
            } catch (Exception ignored) {
            }
            appendToolMessage(pendingCallId, result.toString());
        }
        appendPendingSkippedCalls();
        removeInlineSurface(pendingSurfaceId);
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
        turnUsedTools = false;
        turnAnswerSurface = false;

        try {
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", text);
            synchronized (messages) {
                messages.put(user);
            }
        } catch (Exception error) {
            Log.e(TAG, "Unable to append user message", error);
        }
        addMessageCard(activity.getString(R.string.agent_you), text, true, false);
        notifyChanged();
        beginRun();
    }

    private void supersedeWaiting(String note) {
        if (!waitingSurface) return;
        AgentSurface surface = pendingSurfaceId == null
                ? null : surfaceStore.get(pendingSurfaceId);
        if (surface != null) surfaceStore.supersede(surface, note);
        if (pendingCallId != null) {
            JSONObject result = new JSONObject();
            try {
                result.put("surface_id", surface == null ? "" : surface.id);
                result.put("superseded", true);
                result.put("note", note == null ? "" : note);
            } catch (Exception ignored) {
            }
            appendToolMessage(pendingCallId, result.toString());
        }
        appendPendingSkippedCalls();
        removeInlineSurface(pendingSurfaceId);
        pendingCallId = null;
        pendingSurfaceId = null;
        pendingToolName = null;
        waitingSurface = false;
        notifyChanged();
    }

    private void renderSurfaceInline(AgentSurface surface) {
        if (surface == null || trace == null) return;
        if (AgentSurface.STATUS_DISMISSED.equals(surface.status)
                || AgentSurface.STATUS_SUPERSEDED.equals(surface.status)
                || AgentSurface.STATUS_EXPIRED.equals(surface.status)) {
            return;
        }
        View view = AgentSurfaceRenderer.render(activity, surface,
                AgentSurfaceRenderer.Mode.INLINE, inlineSurfaceCallbacks());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        trace.addView(view, params);
        surfaceViews.put(surface.id, view);
        scrollToLatest();
    }

    private void refreshInlineSurface(AgentSurface surface) {
        if (surface == null) return;
        View old = surfaceViews.remove(surface.id);
        int index = -1;
        if (old != null && old.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) old.getParent();
            index = parent.indexOfChild(old);
            parent.removeView(old);
        }
        if (AgentSurface.STATUS_DISMISSED.equals(surface.status)
                || AgentSurface.STATUS_SUPERSEDED.equals(surface.status)
                || AgentSurface.STATUS_EXPIRED.equals(surface.status)) {
            return;
        }
        View view = AgentSurfaceRenderer.render(activity, surface,
                AgentSurfaceRenderer.Mode.INLINE, inlineSurfaceCallbacks());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        if (index >= 0 && index <= trace.getChildCount()) {
            trace.addView(view, index, params);
        } else {
            trace.addView(view, params);
        }
        surfaceViews.put(surface.id, view);
    }

    private void removeInlineSurface(String surfaceId) {
        if (surfaceId == null) return;
        View view = surfaceViews.remove(surfaceId);
        if (view != null && view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }

    private AgentSurfaceRenderer.Callbacks inlineSurfaceCallbacks() {
        return new AgentSurfaceRenderer.Callbacks() {
            @Override
            public void onAction(AgentSurface surface, String actionId, String value) {
                handleInlineSurfaceAction(surface, actionId, value);
            }

            @Override
            public void onOpen(AgentSurface surface) {
                AgentSurface latest = surfaceStore.get(surface.id);
                if (latest != null) host.openSurfaceFull(latest);
            }

            @Override
            public void onDismiss(AgentSurface surface) {
                dismissSurface(surface);
            }
        };
    }

    private void handleInlineSurfaceAction(AgentSurface surface, String actionId, String value) {
        AgentSurface latest = surfaceStore.get(surface.id);
        if (latest == null) return;
        if ("dismiss".equals(actionId)) {
            dismissSurface(latest);
            return;
        }
        if (latest.blocking && latest.isWaiting()) {
            resumeSurface(latest, actionId, value);
            return;
        }
        if ("toggle".equals(actionId)) {
            toggleChecklist(latest, value);
            return;
        }
        if ("open".equals(actionId) || "open_full".equals(actionId)) {
            host.openSurfaceFull(latest);
            return;
        }
        // Non-blocking actions without a dedicated handler open the full page.
        host.openSurfaceFull(latest);
    }

    private void toggleChecklist(AgentSurface surface, String itemId) {
        JSONArray items = surface.payload.optJSONArray("items");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !itemId.equals(item.optString("id"))) continue;
            try {
                item.put("done", !item.optBoolean("done", false));
            } catch (Exception ignored) {
            }
            break;
        }
        surfaceStore.update(surface);
        refreshInlineSurface(surface);
    }

    private void restoreSurfaces() {
        if (surfaceStore == null || trace == null) return;
        AgentSurface pending = surfaceStore.waitingForConversation(sessionId);
        if (pending != null) {
            pendingSurfaceId = pending.id;
            pendingCallId = pending.callId;
            pendingToolName = pending.type;
            waitingSurface = true;
            activeRun = false;
            setState(STATE_WAITING);
            pendingSkippedCallIds.clear();
            JSONArray skipped = pending.state.optJSONArray("skipped_calls");
            if (skipped != null) {
                for (int i = 0; i < skipped.length(); i++) {
                    String id = skipped.optString(i, "");
                    if (!id.isEmpty()) pendingSkippedCallIds.add(id);
                }
            }
        }
        List<AgentSurface> surfaces = surfaceStore.forConversation(sessionId);
        int from = Math.max(0, surfaces.size() - 8);
        for (int i = from; i < surfaces.size(); i++) {
            AgentSurface surface = surfaces.get(i);
            if (AgentSurface.STATUS_DISMISSED.equals(surface.status)
                    || AgentSurface.STATUS_SUPERSEDED.equals(surface.status)
                    || AgentSurface.STATUS_EXPIRED.equals(surface.status)) continue;
            if (surfaceViews.containsKey(surface.id)) continue;
            renderSurfaceInline(surface);
        }
        if (pending == null) setState(STATE_IDLE);
    }

    private void appendToolMessage(String id, String content) {
        try {
            JSONObject toolMessage = new JSONObject();
            toolMessage.put("role", "tool");
            toolMessage.put("tool_call_id", id);
            toolMessage.put("content", clip(content, 20_000));
            synchronized (messages) {
                messages.put(toolMessage);
            }
            notifyChanged();
        } catch (Exception error) {
            Log.e(TAG, "Unable to append tool message", error);
        }
    }

    private ToolResult runTool(String name, JSONObject args) {
        AgentToolbox.Result result = toolbox.run(name, args);
        ToolResult output = new ToolResult();
        output.content = result.content;
        output.summary = result.summary;
        output.error = result.error;
        return output;
    }

    private JSONArray toolDefinitions() {
        JSONArray all = new JSONArray();
        JSONArray base = toolbox.definitions();
        for (int i = 0; i < base.length(); i++) {
            JSONObject tool = base.optJSONObject(i);
            if (tool != null) all.put(tool);
        }
        JSONArray surfaces = AgentSurfaceTools.definitions();
        for (int i = 0; i < surfaces.length(); i++) {
            JSONObject tool = surfaces.optJSONObject(i);
            if (tool != null) all.put(tool);
        }
        return all;
    }

    private void endConversation() {
        stopRun();
        if (pendingSurfaceId != null) {
            AgentSurface pending = surfaceStore.get(pendingSurfaceId);
            if (pending != null) {
                surfaceStore.dismiss(pending, "conversation ended");
                removeInlineSurface(pending.id);
            }
            pendingSurfaceId = null;
            pendingCallId = null;
            waitingSurface = false;
            if (state == STATE_WAITING) setState(STATE_STOPPED);
        }
        if (onClose != null) onClose.run();
    }

    private void stopRun() {
        AgentControlOverlay.disarm(this);
        if (!activeRun && state != STATE_MODEL && state != STATE_TOOLS) {
            return;
        }
        stopRequested = true;
        generation++;
        activeRun = false;
        synchronized (connectionLock) {
            if (activeConnection != null) {
                try {
                    activeConnection.disconnect();
                } catch (Exception ignored) {
                }
                activeConnection = null;
            }
        }
        setState(STATE_STOPPED);
    }

    private void setState(int newState) {
        boolean wasWorking = isWorking();
        boolean wasWaiting = isWaitingForUser();
        state = newState;
        mainHandler.post(this::updateStopButton);
        if ((wasWorking != isWorking() || wasWaiting != isWaitingForUser())
                && onWorkStateChanged != null) {
            onWorkStateChanged.run();
        }
    }

    private void updateStopButton() {
        if (stopButton == null) return;
        stopButton.setVisibility(isWorking() ? View.VISIBLE : View.GONE);
    }

    private void addMessageCard(String title, String body, boolean user, boolean intoProcess) {
        boolean reading = user;
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        if (reading) {
            card.setBackground(null);
            card.setPadding(0, dp(4), 0, 0);
        } else {
            card.setBackgroundResource(R.drawable.agent_card_bg);
            card.setPadding(dp(12), dp(10), dp(12), dp(12));
        }
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(reading ? 16 : 8);
        card.setLayoutParams(cardParams);

        TextView titleView = new TextView(activity);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        titleView.setTextColor(activity.getColor(user ? R.color.accent : R.color.ink_soft));
        titleView.setTypeface(Fonts.bold());
        titleView.setLetterSpacing(0.18f);
        card.addView(titleView);

        TextView bodyView = new TextView(activity);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, reading ? 17f : 13f);
        bodyView.setTextColor(activity.getColor(R.color.ink));
        bodyView.setLineSpacing(0f, reading ? 1.45f : 1.2f);
        if (reading) {
            bodyView.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
            bodyView.setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY);
        }
        bodyView.setTextIsSelectable(true);
        if (user) {
            bodyView.setText(body);
        } else {
            MarkdownRenderer.setMarkdown(bodyView, body);
        }
        bodyView.setPadding(0, dp(6), 0, 0);
        card.addView(bodyView);

        appendCard(card, intoProcess);
    }

    private void addImageMessageCard(byte[] jpeg) {
        addImageMessageCard(jpeg, "I PERCEIVE.");
    }

    private void addImageMessageCard(byte[] jpeg, String captionText) {
        Bitmap bitmap = null;
        try {
            bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        } catch (Throwable ignored) {
            // A missing preview never blocks the message itself.
        }
        addImageMessageCard(bitmap, captionText);
    }

    private void addImageMessageCard(@Nullable Bitmap bitmap, byte[] jpeg,
                                     String captionText) {
        if (bitmap == null) {
            addImageMessageCard(jpeg, captionText);
            return;
        }
        addImageMessageCard(bitmap, captionText);
    }

    private void addImageMessageCard(@Nullable Bitmap bitmap, String captionText) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(null);
        card.setPadding(0, dp(4), 0, 0);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(16);
        card.setLayoutParams(cardParams);

        TextView titleView = new TextView(activity);
        titleView.setText(R.string.agent_you);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        titleView.setTextColor(activity.getColor(R.color.accent));
        titleView.setTypeface(Fonts.bold());
        titleView.setLetterSpacing(0.18f);
        card.addView(titleView);

        if (bitmap != null) {
            ImageView image = new ImageView(activity);
            image.setImageBitmap(bitmap);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(260));
            imageParams.topMargin = dp(8);
            image.setLayoutParams(imageParams);
            card.addView(image);
        }

        TextView caption = new TextView(activity);
        caption.setText(captionText);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        caption.setTextColor(activity.getColor(R.color.ink));
        caption.setTypeface(Fonts.regular());
        caption.setPadding(0, dp(6), 0, 0);
        card.addView(caption);

        appendCard(card, false);
    }

    private void addReadingReply(String content) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(18);
        card.setLayoutParams(params);

        TextView label = new TextView(activity);
        label.setText(R.string.agent_reply);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        label.setTextColor(activity.getColor(R.color.muted));
        label.setTypeface(Fonts.bold());
        label.setLetterSpacing(0.18f);
        card.addView(label);

        TextView body = new TextView(activity);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        body.setTextColor(activity.getColor(R.color.ink));
        body.setLineSpacing(0f, 1.4f);
        body.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
        body.setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY);
        body.setTextIsSelectable(true);
        body.setPadding(0, dp(8), 0, 0);
        MarkdownRenderer.setMarkdown(body, content);
        card.addView(body);

        appendCard(card, false);
    }

    private void addThinkingCard(String reasoning) {
        if (reasoning == null || reasoning.trim().isEmpty()) return;
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        card.setLayoutParams(params);

        View line = new View(activity);
        line.setBackgroundColor(activity.getColor(R.color.line));
        card.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        TextView label = new TextView(activity);
        label.setText(activity.getString(R.string.agent_thinking_label));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        label.setTextColor(activity.getColor(R.color.muted));
        label.setTypeface(Fonts.bold());
        label.setLetterSpacing(0.18f);
        label.setPadding(0, dp(8), 0, 0);
        card.addView(label);

        TextView body = new TextView(activity);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        body.setTextColor(activity.getColor(R.color.ink_soft));
        body.setLineSpacing(0f, 1.4f);
        body.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
        body.setTextIsSelectable(true);
        body.setPadding(0, dp(5), 0, 0);
        MarkdownRenderer.setMarkdown(body, reasoning);
        card.addView(body);
        appendCard(card, false);
    }

    private void addToolCallCard(String name, String arguments, String meta) {
        addFoldCard("TOOL · " + name,
                meta == null || meta.isEmpty() ? "CALL" : meta,
                prettyJson(arguments), activity.getColor(R.color.accent),
                true, true, null, false);
    }

    private void addToolResultCard(String name, String content, String summary, boolean error) {
        String display = prettyJson(content);
        boolean expanded = display != null && display.length() < 1400;
        addFoldCard("RESULT · " + name,
                summary == null || summary.isEmpty() ? (error ? "ERROR" : "OK") : summary,
                display, activity.getColor(error
                        ? R.color.agent_error_text : R.color.agent_ok),
                expanded, true, null, false);
    }

    private void addFoldCard(String title, String meta, String body, int dotColor,
                             boolean expanded, boolean monospace, String raw,
                             boolean intoProcess) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.agent_card_bg);
        card.setPadding(dp(11), dp(9), dp(11), dp(9));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(8);
        card.setLayoutParams(cardParams);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClickable(true);
        PressMotion.attach(header);

        View dot = new View(activity);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotParams.rightMargin = dp(8);
        dot.setLayoutParams(dotParams);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(dotColor);
        dot.setBackground(circle);
        header.addView(dot);

        TextView titleView = new TextView(activity);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        titleView.setTextColor(activity.getColor(R.color.ink));
        titleView.setTypeface(Fonts.bold());
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleView.setLayoutParams(titleParams);
        header.addView(titleView);

        TextView metaView = new TextView(activity);
        metaView.setText(meta == null ? "" : meta);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        metaView.setTextColor(activity.getColor(R.color.muted));
        metaView.setMaxLines(1);
        metaView.setGravity(Gravity.END);
        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaParams.leftMargin = dp(6);
        metaView.setLayoutParams(metaParams);
        header.addView(metaView);

        ImageView chevron = new ImageView(activity);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(dp(15), dp(15));
        chevronParams.leftMargin = dp(4);
        chevron.setLayoutParams(chevronParams);
        chevron.setImageResource(R.drawable.ic_chevron_down);
        chevron.setColorFilter(activity.getColor(R.color.muted));
        chevron.setRotation(expanded ? 0f : -90f);
        header.addView(chevron);
        card.addView(header);

        LinearLayout bodyContainer = new LinearLayout(activity);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);
        bodyContainer.setPadding(0, dp(7), 0, 0);
        bodyContainer.setVisibility(expanded ? View.VISIBLE : View.GONE);

        TextView bodyView = new TextView(activity);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        bodyView.setTextColor(activity.getColor(R.color.ink_soft));
        bodyView.setLineSpacing(0f, 1.12f);
        bodyView.setTextIsSelectable(true);
        if (monospace) bodyView.setTypeface(Fonts.regular());
        bodyView.setText(clip(body, UI_TEXT_LIMIT));
        bodyContainer.addView(bodyView);

        if (raw != null && !raw.isEmpty() && !raw.equals(body)) {
            TextView rawToggle = new TextView(activity);
            rawToggle.setText(R.string.agent_original);
            rawToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            rawToggle.setTextColor(activity.getColor(R.color.accent));
            rawToggle.setPadding(0, dp(6), 0, 0);
            rawToggle.setClickable(true);
            final boolean[] showingRaw = {false};
            rawToggle.setOnClickListener(v -> {
                showingRaw[0] = !showingRaw[0];
                bodyView.setText(clip(showingRaw[0] ? raw : body, UI_TEXT_LIMIT));
                rawToggle.setText(showingRaw[0] ? R.string.agent_formatted : R.string.agent_original);
            });
            bodyContainer.addView(rawToggle);
        }

        card.addView(bodyContainer);
        header.setBackgroundResource(R.drawable.surface_press_ripple);
        header.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            boolean show = bodyContainer.getVisibility() != View.VISIBLE;
            bodyContainer.setVisibility(show ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(show ? 0f : -90f).setDuration(140L).start();
        });
        PressMotion.attach(header);

        appendCard(card, intoProcess);
    }

    private void addError(String message) {
        TextView view = new TextView(activity);
        view.setText(message);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        view.setTextColor(activity.getColor(R.color.agent_error_text));
        view.setBackgroundResource(R.drawable.agent_card_bg);
        view.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                activity.getColor(R.color.agent_error_bg)));
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        view.setTextIsSelectable(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        view.setLayoutParams(params);
        appendCard(view, false);
        Log.w(TAG, "Agent error: " + message);
    }

    private void appendCard(View card, boolean intoProcess) {
        if (intoProcess) {
            ensureProcessBlock();
            processBody.addView(card);
            processSteps++;
            processMeta.setText(activity.getString(
                    R.string.agent_process_steps, processSteps));
        } else {
            trace.addView(card);
        }
        card.setAlpha(0f);
        card.setTranslationY(dp(8));
        card.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        scrollToBottom();
    }

    private void ensureProcessBlock() {
        if (processBody != null) return;

        LinearLayout wrapper = new LinearLayout(activity);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapperParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapperParams.bottomMargin = dp(8);
        wrapper.setLayoutParams(wrapperParams);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundResource(R.drawable.agent_card_bg);
        header.setPadding(dp(11), dp(9), dp(11), dp(9));
        header.setClickable(true);
        header.setFocusable(true);
        PressMotion.attach(header);

        View dot = new View(activity);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotParams.rightMargin = dp(8);
        dot.setLayoutParams(dotParams);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(activity.getColor(R.color.accent));
        dot.setBackground(circle);
        header.addView(dot);

        TextView titleView = new TextView(activity);
        titleView.setText(R.string.agent_process);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        titleView.setTextColor(activity.getColor(R.color.ink));
        titleView.setTypeface(Fonts.bold());
        header.addView(titleView);

        processMeta = new TextView(activity);
        processMeta.setText(activity.getString(R.string.agent_process_steps, 0));
        processMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        processMeta.setTextColor(activity.getColor(R.color.muted));
        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaParams.leftMargin = dp(8);
        processMeta.setLayoutParams(metaParams);
        header.addView(processMeta);

        Space spacer = new Space(activity);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1f));

        ImageView chevron = new ImageView(activity);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(dp(15), dp(15));
        chevron.setLayoutParams(chevronParams);
        chevron.setImageResource(R.drawable.ic_chevron_down);
        chevron.setColorFilter(activity.getColor(R.color.muted));
        chevron.setRotation(-90f);
        header.addView(chevron);
        wrapper.addView(header);

        processBody = new LinearLayout(activity);
        processBody.setOrientation(LinearLayout.VERTICAL);
        processBody.setPadding(0, dp(6), 0, 0);
        processBody.setVisibility(View.GONE);
        wrapper.addView(processBody);

        header.setBackgroundResource(R.drawable.surface_press_ripple);
        header.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            boolean show = processBody.getVisibility() != View.VISIBLE;
            processBody.setVisibility(show ? View.VISIBLE : View.GONE);
            processExpanded = show;
            chevron.animate().rotation(show ? 0f : -90f).setDuration(140L).start();
            if (show) scrollToBottom();
        });
        PressMotion.attach(header);

        trace.addView(wrapper);
    }

    private String loadApiKey() {
        String stored = preferences.getString(PREF_API_KEY, "");
        return stored == null ? "" : stored.trim();
    }

    private void showKeyDialog() {
        EditText keyInput = new EditText(activity);
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setHint(R.string.agent_api_key_hint);
        keyInput.setText(apiKey == null ? "" : apiKey);
        keyInput.setSingleLine(true);
        keyInput.setTransformationMethod(PasswordTransformationMethod.getInstance());

        FrameLayout holder = new FrameLayout(activity);
        holder.setPadding(dp(20), dp(4), dp(20), 0);
        holder.addView(keyInput, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(activity)
                .setTitle(R.string.agent_settings_title)
                .setView(holder)
                .setPositiveButton(R.string.agent_save, (dialog, which) -> {
                    String key = keyInput.getText().toString().trim();
                    if (key.isEmpty()) return;
                    apiKey = key;
                    preferences.edit().putString(PREF_API_KEY, key).apply();
                    Toast.makeText(activity, R.string.agent_saved, Toast.LENGTH_SHORT).show();
                    byte[] image = pendingImage;
                    pendingImage = null;
                    String pending = pendingSubmission;
                    pendingSubmission = null;
                    if (image != null) {
                        if (pending != null && !pending.trim().isEmpty()) {
                            submitTextWithImage(pending, image);
                        } else {
                            submitImage(image);
                        }
                    } else if (pending != null) {
                        submitText(pending);
                    }
                })
                .setNegativeButton(R.string.agent_cancel, (dialog, which) -> {
                    pendingImage = null;
                    pendingSubmission = null;
                })
                .setOnCancelListener(dialog -> {
                    pendingImage = null;
                    pendingSubmission = null;
                })
                .show();
    }

    public void scrollToLatest() {
        scrollToBottom();
    }

    private void scrollToBottom() {
        scrollView.post(() -> scrollView.post(
                () -> scrollView.fullScroll(View.FOCUS_DOWN)));
    }

    private void hideKeyboard(View view) {
        InputMethodManager manager =
                (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showKeyboard(View view) {
        InputMethodManager manager =
                (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                activity.getResources().getDisplayMetrics()));
    }

    private JSONObject parseJson(String raw) {
        try {
            return new JSONObject(raw == null || raw.trim().isEmpty() ? "{}" : raw);
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private String prettyJson(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (trimmed.startsWith("{")) {
                    return new JSONObject(trimmed).toString(2);
                }
                return new JSONArray(trimmed).toString(2);
            } catch (Exception ignored) {
            }
        }
        return raw;
    }

    private String optionalString(JSONObject object, String key) {
        if (object == null) return "";
        Object value = object.opt(key);
        return value == null || value == JSONObject.NULL ? "" : String.valueOf(value);
    }

    private String readAll(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) >= 0) {
                out.append(buffer, 0, count);
                if (out.length() > 4_000_000) break;
            }
        }
        return out.toString();
    }

    private String clip(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit ? value : value.substring(0, limit) + "\n…";
    }

    private String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class HttpResult {
        JSONObject message;
        String error;
    }

    private static final class ToolResult {
        String content = "{}";
        String summary = "";
        boolean error;
    }
}
