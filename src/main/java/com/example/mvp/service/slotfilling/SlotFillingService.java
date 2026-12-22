package com.example.mvp.service.slotfilling;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 槽位收集（站 50，对齐 customer_work 的 {@code capability/slotfilling}）。
 *
 * <p><b>它解决的不是「会问」，而是三件模型做不好的事</b>（customer_work 的原话，这里沿用）：
 * <ol>
 *   <li><b>跨轮持久化</b>：收集进度落库 —— 模型靠对话历史记住，
 *       历史一被裁剪就忘了已经问过什么；</li>
 *   <li><b>格式校验</b>：订单号按正则抽取 —— 模型不会把「上次那个单」当成订单号；</li>
 *   <li><b>不漏项</b>：必填项由表单定义 —— 模型在长对话里会忘记问其中一项。</li>
 * </ol>
 *
 * <p>⚠️ 本服务<b>不发起任何业务动作</b>：收集齐了也只是把值交回给模型，
 * 由模型继续走「资格校验 → 登记申请」。刻意不在这里直接退款 ——
 * 那会绕开资格校验那道闸。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class SlotFillingService {

    /** 一个槽位：有名字、展示名、缺失时的追问语、是否必填、可选的抽取正则。 */
    public record Slot(String name, String displayName, String askPrompt, boolean required, Pattern pattern) {

        public static Slot withPattern(String name, String displayName, String askPrompt, String regex) {
            return new Slot(name, displayName, askPrompt, true, Pattern.compile(regex));
        }

        public static Slot freeText(String name, String displayName, String askPrompt) {
            return new Slot(name, displayName, askPrompt, true, null);
        }

        /** 尝试从用户原话里抽这个槽位的值；没有正则或没命中时返回 null。 */
        public String extract(String userText) {
            if (pattern == null || userText == null) {
                return null;
            }
            Matcher m = pattern.matcher(userText);
            return m.find() ? m.group() : null;
        }
    }

    /** 一张表单：名字 + 槽位定义。 */
    public record SlotFillingForm(String name, List<Slot> slots) {
    }

    /** 收集进度：已收集的槽位 + 上一轮正在追问的槽位。 */
    public static final class Progress {

        private final Map<String, String> collected = new LinkedHashMap<>();
        private String asking;

        /** 可写视图（内部推进用）。 */
        Map<String, String> mutable() {
            return collected;
        }

        /** 只读快照（对外暴露用）。 */
        public Map<String, String> collected() {
            return Collections.unmodifiableMap(new LinkedHashMap<>(collected));
        }

        public String asking() {
            return asking;
        }

        void asking(String slotName) {
            this.asking = slotName;
        }
    }

    /** 一轮收集的结果。 */
    public record SlotFillingResult(boolean complete, Map<String, String> values, String nextPrompt) {
    }

    public static final String FORM_REFUND = "refund";

    /** 订单号：SO 开头 + 12~20 位字母数字（与 {@code ToolParamValidator.ORDER_NO} 同形状）。 */
    private static final String ORDER_NO_REGEX = "(SO[0-9A-Z]{12,20})";

    /** 表单登记表：formName → 表单。新增业务表单时在这里登记。 */
    private static final Map<String, SlotFillingForm> FORMS = new LinkedHashMap<>();

    static {
        FORMS.put(FORM_REFUND, new SlotFillingForm(FORM_REFUND, List.of(
                Slot.withPattern("orderNo", "订单号", "请提供需要退款的订单号。", ORDER_NO_REGEX),
                Slot.freeText("reason", "退款原因", "请简要说明退款原因（如：质量问题 / 七天无理由 / 拍错了）。"))));
    }

    /** 登记一张新表单（退货 / 换货等业务场景各自登记自己的槽位）。 */
    public static void registerForm(SlotFillingForm form) {
        FORMS.put(form.name(), form);
    }

    /**
     * ★ 站 76：<b>意图 → 表单</b> 的绑定表（静态只读）。
     *
     * <p><b>为什么是「意图 → 表单」而不是工具里写死</b>：
     * 工具里写死 {@code FORM_REFUND} 意味着「哪个场景该收哪些字段」散落在工具代码里，
     * 加一个退货表单就要改工具；而这一层只回答一件事：
     * <b>本轮这个意图，应该走哪张表单</b>。</p>
     *
     * <p>⚠️ <b>为什么用字面量 {@code "refund"} 而不是 {@code IntentGroups.REFUND}</b>：
     * service 层不反向依赖 agent 层（那边已经依赖 service 了）⇒ 两处字面量的一致性
     * 由 {@code SlotFormAlignmentTest} 盯着（这正是本项目的做法：
     * <b>能少一处依赖就少一处，用测试守住漂移</b>）。</p>
     */
    private static final Map<String, String> FORM_BY_INTENT = new LinkedHashMap<>();

    static {
        FORM_BY_INTENT.put("refund", FORM_REFUND);
    }

    /**
     * 本轮意图对应的表单名。
     *
     * @param intent 意图名（可空）
     * @return 表单名；没有绑定 ⇒ <b>null</b>（调用方负责明确说明，不静默换一张表单）
     */
    public static String formForIntent(String intent) {
        if (intent == null) {
            return null;
        }
        return FORM_BY_INTENT.get(intent.trim().toLowerCase());
    }

    /** 绑定表（只读视图，供对齐测试遍历）。 */
    public static Map<String, String> intentFormBindings() {
        return Collections.unmodifiableMap(FORM_BY_INTENT);
    }

    /** 取表单；没有这张表单时返回 null（调用方负责降级说明）。 */
    public static SlotFillingForm form(String name) {
        return name == null ? null : FORMS.get(name);
    }

    private final SlotFillingStore store;

    @Autowired
    public SlotFillingService(SlotFillingStore store) {
        this.store = store;
    }

    /**
     * 提交一轮用户原话，推进收集。
     *
     * @param sessionId 会话号
     * @param userId    当前用户（<b>必填</b>：进度是用户级数据，不能按会话号裸查）
     * @param form      表单名
     * @param userText  用户这一轮的原话（<b>原样传入，不要模型改写</b>）
     */
    public SlotFillingResult submit(String sessionId, String userId, String form, String userText) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "缺少会话号，无法推进信息收集");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能推进信息收集");
        }
        SlotFillingForm formDef = form(form);
        if (formDef == null) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "未知的信息收集表单：" + form);
        }
        String key = key(sessionId, form);
        Progress progress = store.find(key, userId);
        if (progress == null) {
            progress = new Progress();
        }

        // 1) 上一轮在追问的自由文本槽位：整句作为其值
        if (progress.asking() != null && userText != null && !userText.isBlank()) {
            Slot asked = findSlot(formDef, progress.asking());
            if (asked != null && asked.pattern() == null) {
                progress.mutable().put(asked.name(), userText.trim());
            }
        }
        // 2) 带正则的未填槽位：尝试抽取
        for (Slot slot : formDef.slots()) {
            if (!progress.collected().containsKey(slot.name())) {
                String value = slot.extract(userText);
                if (value != null) {
                    progress.mutable().put(slot.name(), value);
                }
            }
        }
        // 3) 找下一个还缺的必填槽位，作为本轮的追问对象
        Slot next = null;
        for (Slot slot : formDef.slots()) {
            if (slot.required() && !progress.collected().containsKey(slot.name())) {
                next = slot;
                break;
            }
        }
        progress.asking(next == null ? null : next.name());
        store.save(key, userId, sessionId, form, progress);

        Map<String, String> values = progress.collected();
        return new SlotFillingResult(next == null, values, next == null ? null : next.askPrompt());
    }

    /** 看一眼当前收集进度（诊断用，不推进）。 */
    public Progress peek(String sessionId, String userId, String form) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return null;
        }
        return store.find(key(sessionId, form), userId);
    }

    /** 结束会话时清理。 */
    public void reset(String sessionId, String userId, String form) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return;
        }
        store.delete(key(sessionId, form), userId);
    }

    private Slot findSlot(SlotFillingForm form, String name) {
        for (Slot slot : form.slots()) {
            if (slot.name().equals(name)) {
                return slot;
            }
        }
        return null;
    }

    private static String key(String sessionId, String form) {
        return sessionId + ":" + form;
    }
}
