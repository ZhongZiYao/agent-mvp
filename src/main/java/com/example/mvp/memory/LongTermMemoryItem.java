package com.example.mvp.memory;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * ★ 站 32 阶段二：<b>长期记忆条目</b> —— 用户维度的「一条值得记住的事实」。
 *
 * <p>形状对齐 ragent 的 {@code AgentMemoryItem}（{@code agent/memory/}）。
 * 本项目做了一处简化：{@link #id()} 用 <b>String</b>（表主键的字符串形式）而不是 Long ——
 * 因为它要出现在<b>裁决器的输出里</b>（{@code targetId}），
 * 模型给出字符串比给出数字更不容易出错。</p>
 *
 * <h3>★ 站 32 阶段三补：分类标签</h3>
 * <p>为什么需要分类：<b>相关性召回对「身份类」记忆是失灵的</b> ——
 * 「我叫张三」在问「今天天气」时与问题没有任何共同 gram ⇒ 召不回来
 * ⇒ 模型那一轮不知道用户是谁。<br>
 * ⇒ 给记忆打<b>三类</b>标签：</p>
 * <ul>
 *   <li><b>IDENTITY（身份）</b>：关于「用户是谁」的事实 ⇒ <b>无条件注入</b>
 *       （不管问什么，它都成立）；</li>
 *   <li><b>PREFERENCE（偏好）</b>：用户喜欢/不喜欢什么 ⇒ 相关性召回；</li>
 *   <li><b>CONSTRAINT（约束）</b>：用户给的红线（「不要打电话」）⇒ 相关性召回。</li>
 * </ul>
 *
 * @param id              记忆 id（表主键的字符串形式）
 * @param content         记忆正文（<b>一句事实</b>，不是转述、不是评价）
 * @param category        分类标签：IDENTITY / PREFERENCE / CONSTRAINT
 * @param sourceType      来源类型：BACKGROUND（后台抽取）/ FLUSH（模型主动落盘）
 * @param sourceMessageId 来源消息号（可追溯到「这句话是从哪条消息学来的」）
 * @param expressedAt     这条事实在对话里被表达的时间
 */
public record LongTermMemoryItem(
        String id,
        String content,
        Category category,
        String sourceType,
        String sourceMessageId,
        LocalDateTime expressedAt) {

    /**
     * 记忆分类。
     *
     * <p>★ 只有 {@link #IDENTITY} 会被<b>无条件注入</b>；其余两类走相关性召回。</p>
     */
    public enum Category {
        /** 身份：关于「用户是谁」的事实（姓名、工号、地址、抬头、身份标签）。 */
        IDENTITY,
        /** 偏好：用户喜欢/习惯什么。 */
        PREFERENCE,
        /** 约束：用户明确划的红线。 */
        CONSTRAINT;

        /** 解析（大小写不敏感）；认不出来时回退到 {@link #PREFERENCE}。 */
        public static Category parse(String text) {
            if (text == null || text.isBlank()) {
                return PREFERENCE;
            }
            String key = text.trim().toUpperCase();
            for (Category c : values()) {
                if (c.name().equals(key)) {
                    return c;
                }
            }
            return PREFERENCE;
        }

        /** 中文名（前端展示用）。 */
        public String label() {
            return switch (this) {
                case IDENTITY -> "身份";
                case PREFERENCE -> "偏好";
                case CONSTRAINT -> "约束";
            };
        }
    }

    /**
     * ★ 规则分类器 —— <b>兜底</b>，不是主判。
     *
     * <p><b>为什么要有规则兜底</b>：裁决器（模型）判分类会有两种失败 ——
     * ① 不给 category（字段缺省）；② 给错。
     * 而<b>身份类判错的代价是「少注入一条本该无条件注入的记忆」</b>
     * ⇒ 必须有一道确定性的兜底。</p>
     *
     * <p><b>为什么规则要【偏宽松】</b>：把一条偏好误判成身份 ⇒ 代价是「多注入一条记忆」（轻微）；
     * 而把一条身份误判成偏好 ⇒ 代价是「模型不知道用户是谁」（明显）。
     * ⇒ <b>宁可多判身份</b>。</p>
     */
    public static Category classify(String content) {
        if (content == null || content.isBlank()) {
            return Category.PREFERENCE;
        }
        String text = content.trim();
        // ★ 标记词要【大小写不敏感】——「我是VIP客户」里的 VIP 与标记词「我是vip」只差大小写
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : IDENTITY_MARKERS) {
            if (lower.contains(marker.toLowerCase(Locale.ROOT))) {
                return Category.IDENTITY;
            }
        }
        return Category.PREFERENCE;
    }

    /**
     * 身份类标记词（<b>任一命中即判为身份</b>）。
     *
     * <p>覆盖三类说法：①「我叫 / 我的名字是」；②「我的 + 身份名词」；
     * ③「我是 + 身份名词」。</p>
     */
    private static final String[] IDENTITY_MARKERS = {
            // ① 姓名
            "我叫", "我的名字", "名字叫", "我的姓名",
            // ② 我的 + 身份名词
            "我的工号", "我的账号", "我的帐号", "我的手机号", "我的邮箱", "我的地址", "我的住址",
            "我的收货地址", "我的生日", "我的年龄", "我的职位", "我的公司", "我的身份证",
            "我的抬头", "我的发票抬头", "我的电话", "我的会员", "我的昵称",
            // ③ 我是 + 身份
            "我是会员", "我是vip", "我是学生", "我是老师", "我是医生", "我是程序员",
            "我是工程师", "我是设计师", "我是运营", "我是客服",
    };

    /** 来源类型：后台抽取。 */
    public static final String SOURCE_BACKGROUND = "BACKGROUND";

    /** 来源类型：模型主动落盘（阶段三的 {@code flush_memory} 工具用）。 */
    public static final String SOURCE_FLUSH = "FLUSH";

    /**
     * 当前有效记忆的快照 —— 「这个用户目前记得什么」。
     *
     * <p>⚠️ <b>「有效」= {@code invalid_at IS NULL}</b>：
     * 删除走的是<b>失效</b>而不是物理删除（对齐 ragent）
     * ⇒ 好处是「这条记忆什么时候被删的、为什么被删的」在数据上可查。</p>
     */
    public record Snapshot(List<LongTermMemoryItem> items) {

        public static Snapshot empty() {
            return new Snapshot(List.of());
        }

        /** 记忆正文列表（按写入顺序）。 */
        public List<String> contents() {
            return items.stream().map(LongTermMemoryItem::content).toList();
        }

        public boolean hasItems() {
            return !items.isEmpty();
        }
    }
}
