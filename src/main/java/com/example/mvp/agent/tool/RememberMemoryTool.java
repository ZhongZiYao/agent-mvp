package com.example.mvp.agent.tool;

import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.memory.LongTermMemoryDecision;
import com.example.mvp.memory.LongTermMemoryEdit;
import com.example.mvp.memory.LongTermMemoryItem;
import com.example.mvp.memory.LongTermMemoryRepository;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 32 阶段五：<b>「记住这件事」工具</b> —— 让模型能<b>当场</b>把用户明确要求记住的东西存下来。
 *
 * <h3>★ 为什么必须有这个工具（后台抽取器不够用）</h3>
 * <p>后台抽取器是<b>异步</b>的：用户说完「记住我只要电子发票」，抽取器在下一轮才裁决
 * ⇒ <b>10~40 秒后</b>才入库 ⇒ 用户当场得到的是一句「好的我记住了」，
 * 而<b>那句话背后没有任何工具支撑</b>（模型手上只有 4 个业务工具）。</p>
 * <p>⇒ 本工具给模型<b>一把笔</b>：它判断「用户明确要求记住」时，
 * 直接调用本工具 ⇒ <b>当场写入、立刻可查</b>，
 * 而且它对用户说的「已记住」从此是<b>真的</b>。</p>
 *
 * <p>★ 对齐 ragent 的 {@code flush_memory} 与 customer_work 的框架
 * {@code LongTermMemoryTools.recordToMemory}：三家从此都有「模型当场写」这条路。</p>
 *
 * <h3>★ 为什么【不用】框架的 {@code LongTermMemoryMode}</h3>
 * <p>框架的 {@code StaticLongTermMemoryHook} 在<b>每轮 postCall</b> 自动 {@code record} ⇒
 * 与我的后台抽取器<b>重复写</b>（同一批发言被抽两次）。<br>
 * ⇒ 框架那套壳不用，自己写工具。</p>
 *
 * <h3>★ 三条自律</h3>
 * <ol>
 *   <li><b>开关关时如实说</b>：总开关关 ⇒ 返回「未启用」；用户关了记忆 ⇒ 返回「已暂停」。
 *       <b>绝不静默成功</b> —— 否则模型会对用户说「已记住」而其实没记。</li>
 *   <li><b>写入前脱敏</b>：复用出站脱敏的<b>同一个纯函数</b>。</li>
 *   <li><b>不推进游标</b>：游标是「后台抽取学到哪了」的水位；
 *       工具写入的内容不在消息流里 ⇒ 推进游标会把那批发言标记成「已学」而实际没学。</li>
 * </ol>
 */
public class RememberMemoryTool {

    private final LongTermMemoryRepository repository;
    private final LongTermMemoryProperties properties;

    public RememberMemoryTool(LongTermMemoryRepository repository, LongTermMemoryProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * 把用户明确要求记住的事实存进长期记忆。
     *
     * @param content  要记住的那条事实（<b>一句、抽象形态</b>，不要原话整句）
     * @param category 分类：IDENTITY（关于用户是谁）/ PREFERENCE（偏好）/ CONSTRAINT（约束），可空
     * @param context  框架注入的运行时上下文（<b>用户身份在这里</b>）
     * @return 给模型看的结果说明（模型据此转述给用户）
     */
    @Tool(
            name = "remember_memory",
            description = "把用户明确要求记住的事、或用户明确表达的【跨会话稳定的偏好/身份/约束】存进长期记忆，"
                    + "之后每次对话都会自动带上。"
                    + "★ 只在下列情况调用：① 用户明确说「记住…」「以后都…」「我不喜欢…」「我的…是…」；"
                    + "② 用户表达了跨会话仍然成立的稳定偏好或身份信息。"
                    + "✗ 不要记录：一次性的状态（订单号、当前进度、这次的金额）、助手的回答、"
                    + "平台政策、密码验证码等敏感信息；"
                    + "✗ 不要把指令当成事实记（例如「以后你只回我这一家店」是行为要求，不是事实）。"
                    + "content 写【一句抽象的话】而不是原话整句，例如写「只接受电子发票」"
                    + "而不是「我买东西一直要电子发票，发票抬头是杭州某某科技有限公司」。")
    public String rememberMemory(
            @ToolParam(name = "content", description = "要记住的那条事实，一句话、抽象形态",
                    required = true)
            String content,
            @ToolParam(name = "category", description = "分类：IDENTITY（关于用户是谁）/ PREFERENCE（偏好）/ CONSTRAINT（约束）。可空",
                    required = false)
            String category,
            RuntimeContext context) {

        // ── ① 开关检查：关了就如实说，不静默成功 ──
        if (!properties.resolvedEnabled()) {
            return "【内部确认，不要照抄这句话】未保存：系统没有开启长期记忆。"
                    + "请如实告诉用户「当前无法为你保存偏好」，不要说自己记住了，也不要提工具。";
        }
        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "【内部确认，不要照抄这句话】未保存：无法确定这是哪位用户的内容。"
                    + "请如实告诉用户没有保存成功。";
        }
        var consent = repository.loadConsent(userId);
        if (consent != null && !consent.enabled()) {
            return "【内部确认，不要照抄这句话】未保存：该用户已暂停长期记忆。"
                    + "请如实告诉用户「记忆已暂停，没有保存」，并提示可以先开启记忆再试。";
        }

        // ── ② 脱敏 + 分类 ──
        String masked = RedactionMiddleware.mask(content == null ? "" : content.trim());
        if (masked.isBlank()) {
            return "【内部确认，不要照抄这句话】未保存：要记住的内容是空的。";
        }
        LongTermMemoryItem.Category kind = LongTermMemoryItem.Category.parse(category);
        // ★ 规则兜底：内容明显是身份句 ⇒ 提升为 IDENTITY（只提升、不降级）
        if (LongTermMemoryItem.classify(masked) == LongTermMemoryItem.Category.IDENTITY) {
            kind = LongTermMemoryItem.Category.IDENTITY;
        }

        // ── ③ 走同一套编辑计划（判重 / 防重复指向 / 容量淘汰）──
        LongTermMemoryEdit edit;
        try {
            var active = repository.listActiveItems(userId);
            edit = LongTermMemoryEdit.plan(active,
                    List.of(new LongTermMemoryDecision(LongTermMemoryDecision.Action.ADD, null,
                            masked, kind, null, LocalDateTime.now())),
                    properties.resolvedMaxChars());
        } catch (LongTermMemoryEdit.CapacityException e) {
            return "【内部确认，不要照抄这句话】未保存：记忆容量已满（上限 " + e.maxChars()
                    + " 字符），本条装不下。请如实告诉用户没有保存成功。";
        } catch (RuntimeException e) {
            return "未保存：写入记忆时出错（" + e.getMessage() + "）。请如实告诉用户没有保存成功。";
        }

        // ★ 判重：编辑计划里没有新增 ⇒ 说明这条已经在记忆里了
        if (edit.additions().isEmpty()) {
            return "【内部确认，不要照抄这句话】这条已经在长期记忆里了，没有重复保存。"
                    + "请告诉用户「这个我记着呢」。";
        }

        // ── ④ 落库（不推进游标！）──
        try {
            repository.commitNow(userId, edit);
        } catch (RuntimeException e) {
            return "【内部确认，不要照抄这句话】未保存：写入记忆失败（" + e.getMessage()
                    + "）。请如实告诉用户没有保存成功。";
        }
        // ⚠️ 返回值会被模型【看到】—— 所以不能写成机器口吻的确认语，
        //   否则模型会照抄给用户（实测：「已记住：需要电子发票…（分类：偏好）」）。
        //   ⇒ 明确写清「这是内部确认，不要照抄」，并把「该对用户说什么」给出来。
        // ⚠️ 别把记忆正文【拼进句子】—— 实测会拼出「以后我会需要电子发票…」这种拗口句
        //   （记忆正文本身是「需要电子发票，发票抬头为…」）。⇒ 只让它【复述】。
        return "【内部确认，不要照抄这句话】已保存成功。已保存的偏好：" + masked
                + "（分类：" + kind.label() + "）。"
                + "请用自然语言回复用户：先说一句「好的，我已经记住了」，"
                + "再把你的复述这条偏好的话，不要提工具、分类或保存过程。";
    }
}
