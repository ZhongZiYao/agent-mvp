package com.example.mvp.agent.context;

import com.example.mvp.config.MemoryProperties;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 32 阶段一：<b>工具结果裁剪器</b> —— 一轮上下文预算的第一道闸。
 *
 * <h3>它解决什么</h3>
 * <p>站 32 已经在<b>工具侧</b>给单条检索结果封了顶（{@code mvp.rag.injection-max-chars}，
 * 默认 800）⇒ 一次检索不会把上下文撑爆。但<b>跨轮累积</b>没人管：
 * 聊到第 20 轮，上下文里躺着 20 条 800 字的历史检索结果 ⇒
 * 「一轮上下文的总预算」形同虚设。</p>
 *
 * <h3>做法（对齐 ragent 的 {@code AgentContextTrimmer}）</h3>
 * <ol>
 *   <li><b>按工具循环切分上下文</b>：一条带 {@code tool_use} 的 assistant 消息开启一个循环，
 *       遇到用户消息或纯文本回答即闭合；</li>
 *   <li><b>保护三部分</b>：本轮（最后一个用户消息之后的循环）、未闭合的循环
 *       （还有 {@code tool_use} 没等到结果）、以及最近 N 个已闭合循环；</li>
 *   <li><b>只裁白名单里的工具</b>（默认 {@code search_policy}）——
 *       裁剪必须是<b>可重新获取</b>的，否则模型就永远拿不到那份事实了；</li>
 *   <li><b>把老工具结果正文换成占位</b>，<b>保留配对 id</b>
 *       （{@code tool_use.id} 与 {@code tool_result.id} 必须继续配得上，
 *       否则下一轮模型看到的是「有调用没结果」）；</li>
 *   <li><b>不删消息、不改条数</b> —— 只换结果正文。</li>
 * </ol>
 *
 * <h3>★ 占位为什么必须带「原入参」和「可重新调用」</h3>
 * <p>占位只写「已省略」是不够的：模型会以为那次查询<b>没有结果</b>，
 * 于是要么重复调用，要么凭前文的转述作答（那正是错的）。
 * 所以占位里带上<b>原入参</b>（当时查的是什么）和<b>「需要时可重新调用」</b>。</p>
 *
 * <h3>★ 为什么占位比原文还长时要跳过</h3>
 * <p>{@code reclaimable = 原文字符数 - 占位长度}，只有 <b>&gt; 0</b> 才裁。
 * 否则会出现「为了省空间反而变大」的荒唐结果。</p>
 *
 * <p><b>对照 ragent</b>：{@code AgentContextTrimmer}（{@code agent/memory/}）。
 * 本类是它的等价实现，语义（保护范围、占位格式、配对 id、白名单）逐条对齐。</p>
 */
public class AgentContextTrimmer {

    /**
     * 占位前缀 —— <b>识别已裁剪块的唯一依据</b>。
     *
     * <p>★ 为什么用前缀识别而不是 metadata：裁剪会<b>反复</b>发生在同一段上下文上
     * （每轮都再看一次），若用 metadata 标记，就得额外维护「哪些块已经被裁过」；
     * 而占位文本本身就是证据。</p>
     */
    public static final String EVICTED_PREFIX = "[历史工具结果已省略，原长 ";

    private static final String EVICTED_CHARS = " 字符";
    private static final String EVICTED_INPUT = "，原入参 ";
    private static final String EVICTED_SUFFIX = "，需要时可重新调用]";

    /** 长入参截断，避免占位比原文还长。 */
    private static final int EVICTED_INPUT_MAX_CHARS = 120;

    private final MemoryProperties properties;

    public AgentContextTrimmer(MemoryProperties properties) {
        this.properties = properties;
    }

    /**
     * 就地裁剪：把过老的工具结果正文换成占位。
     *
     * @param messages 上下文消息列表（会被就地修改）
     * @return 裁剪结果（含替换映射，供调用方同步上行列表）
     */
    public TrimResult trimInPlace(List<Msg> messages) {
        if (messages == null || messages.isEmpty()) {
            return TrimResult.UNCHANGED;
        }
        int totalChars = AgentContextChars.total(messages);
        if (totalChars <= properties.resolvedTrimTriggerChars()) {
            return TrimResult.UNCHANGED;
        }

        List<Cycle> cycles = splitCycles(messages);
        Set<Integer> protectedCycles = protectedCycles(messages, cycles, properties.resolvedKeepRecentCycles());
        List<Candidate> candidates = collectCandidates(messages, cycles, protectedCycles,
                properties.resolvedEvictableTools());
        if (candidates.isEmpty()) {
            return TrimResult.UNCHANGED;
        }

        int reclaimable = candidates.stream().mapToInt(Candidate::reclaimable).sum();
        Map<Msg, Msg> replacements = apply(messages, candidates);
        return new TrimResult(reclaimable, replacements);
    }

    /**
     * 按工具循环切分：一条带 {@code tool_use} 的 assistant 消息开启一个循环，
     * 遇到用户消息或纯文本回答即闭合。
     */
    private List<Cycle> splitCycles(List<Msg> messages) {
        List<Cycle> cycles = new ArrayList<>();
        Cycle current = null;
        for (int i = 0; i < messages.size(); i++) {
            Msg msg = messages.get(i);
            MsgRole role = msg.getRole();
            if (role == MsgRole.TOOL) {
                if (current != null) {
                    current.toolIndexes().add(i);
                    for (ToolResultBlock block : msg.getContentBlocks(ToolResultBlock.class)) {
                        current.pendingIds().remove(block.getId());
                    }
                }
                continue;
            }
            List<ToolUseBlock> toolUses = msg.getContentBlocks(ToolUseBlock.class);
            if (role == MsgRole.ASSISTANT && !toolUses.isEmpty()) {
                current = new Cycle(i, new ArrayList<>(), new HashSet<>());
                for (ToolUseBlock block : toolUses) {
                    current.pendingIds().add(block.getId());
                }
                cycles.add(current);
                continue;
            }
            current = null;
        }
        return cycles;
    }

    /**
     * 本轮和未闭合的循环额外保护、<b>不占配额</b>；
     * {@code keepRecentCycles} 只在本轮之前计数。
     */
    private Set<Integer> protectedCycles(List<Msg> messages, List<Cycle> cycles, int keepRecentCycles) {
        int turnStart = lastUserIndex(messages);
        Set<Integer> result = new HashSet<>();
        int kept = 0;
        for (int i = cycles.size() - 1; i >= 0; i--) {
            Cycle cycle = cycles.get(i);
            if (cycle.startIndex() > turnStart || !cycle.pendingIds().isEmpty()) {
                result.add(i);
                continue;
            }
            if (kept < keepRecentCycles) {
                result.add(i);
                kept++;
            }
        }
        return result;
    }

    /** 取不到用户消息返回 -1 ⇒ 全部循环落保护区。 */
    private int lastUserIndex(List<Msg> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getRole() == MsgRole.USER) {
                return i;
            }
        }
        return -1;
    }

    private List<Candidate> collectCandidates(List<Msg> messages, List<Cycle> cycles,
                                              Set<Integer> protectedCycles, List<String> evictableTools) {
        List<Candidate> candidates = new ArrayList<>();
        for (int c = 0; c < cycles.size(); c++) {
            if (protectedCycles.contains(c)) {
                continue;
            }
            Cycle cycle = cycles.get(c);
            Map<String, String> inputs = toolInputs(messages.get(cycle.startIndex()));
            for (int msgIndex : cycle.toolIndexes()) {
                for (ToolResultBlock block : messages.get(msgIndex).getContentBlocks(ToolResultBlock.class)) {
                    // 工具名为空即框架级错误结果，跳过；非白名单工具不裁（不可重新获取的事实不能丢）
                    if (block.getName() == null || !evictableTools.contains(block.getName()) || isEvicted(block)) {
                        continue;
                    }
                    int originChars = AgentContextChars.ofOutput(block);
                    String preview = preview(originChars, inputs.get(block.getId()));
                    int reclaimable = originChars - preview.length();
                    if (reclaimable > 0) {
                        candidates.add(new Candidate(msgIndex, block, reclaimable, preview));
                    }
                }
            }
        }
        return candidates;
    }

    /** 按 {@code tool_use.id} 配对取入参，整个打平不按工具名解析。 */
    private Map<String, String> toolInputs(Msg msg) {
        Map<String, String> inputs = new HashMap<>();
        if (msg == null) {
            return inputs;
        }
        for (ToolUseBlock block : msg.getContentBlocks(ToolUseBlock.class)) {
            inputs.put(block.getId(), clipInput(String.valueOf(block.getInput())));
        }
        return inputs;
    }

    /** SDK 把空入参归一成空 Map，这里拿到的总是 Map 的字符串形式。 */
    private String clipInput(String input) {
        if (input == null) {
            return null;
        }
        return input.length() <= EVICTED_INPUT_MAX_CHARS
                ? input
                : input.substring(0, EVICTED_INPUT_MAX_CHARS) + "…";
    }

    /**
     * 原位替换：先全部重建再统一 set，中途异常不改 messages。
     *
     * <p>★ 用 {@code Msg#withContent} 而不是 {@code Msg.builder()}：
     * {@code withContent} 保留 id / name / role / metadata / timestamp（javap -c 实测），
     * 而 {@code Msg.builder()} 重建会<b>丢掉 metadata</b> ——
     * 框架把「结束原因」等写在 metadata 里，丢了就会静默退回默认值
     * （customer_work 站 23 踩过这个坑）。</p>
     */
    private Map<Msg, Msg> apply(List<Msg> messages, List<Candidate> candidates) {
        Map<ToolResultBlock, Candidate> hit = new IdentityHashMap<>();
        Set<Integer> touched = new HashSet<>();
        for (Candidate candidate : candidates) {
            hit.put(candidate.block(), candidate);
            touched.add(candidate.msgIndex());
        }
        Map<Integer, Msg> staged = new LinkedHashMap<>();
        Map<Msg, Msg> replacements = new IdentityHashMap<>();
        for (int msgIndex : touched) {
            Msg origin = messages.get(msgIndex);
            List<ContentBlock> rebuilt = new ArrayList<>(origin.getContent().size());
            for (ContentBlock block : origin.getContent()) {
                Candidate candidate = block instanceof ToolResultBlock result ? hit.get(result) : null;
                rebuilt.add(candidate == null ? block : evict(candidate));
            }
            Msg replaced = origin.withContent(rebuilt);
            staged.put(msgIndex, replaced);
            replacements.put(origin, replaced);
        }
        staged.forEach(messages::set);
        return replacements;
    }

    /** 重建带全 id/name/metadata/state —— 漏 state 会把挂起/失败洗成默认值。 */
    private ToolResultBlock evict(Candidate candidate) {
        ToolResultBlock origin = candidate.block();
        return ToolResultBlock.builder()
                .id(origin.getId())
                .name(origin.getName())
                .output(TextBlock.builder().text(candidate.preview()).build())
                .metadata(origin.getMetadata())
                .state(origin.getState())
                .build();
    }

    /** 占位带原入参，让模型知道当时问的是什么；配不上 {@code tool_use} 时不写入参。 */
    private String preview(int originChars, String input) {
        StringBuilder text = new StringBuilder(EVICTED_PREFIX).append(originChars).append(EVICTED_CHARS);
        if (input != null) {
            text.append(EVICTED_INPUT).append(input);
        }
        return text.append(EVICTED_SUFFIX).toString();
    }

    /** 靠占位前缀识别已清理块，不依赖 metadata。 */
    public static boolean isEvicted(ToolResultBlock block) {
        List<ContentBlock> output = block.getOutput();
        return output != null
                && output.size() == 1
                && output.get(0) instanceof TextBlock text
                && text.getText() != null
                && text.getText().startsWith(EVICTED_PREFIX);
    }

    /**
     * 裁剪结果。
     *
     * @param reclaimedChars 回收掉的字符数
     * @param replacements   原消息 → 替换后消息（按引用比对）
     */
    public record TrimResult(int reclaimedChars, Map<Msg, Msg> replacements) {

        public static final TrimResult UNCHANGED = new TrimResult(0, Map.of());

        public boolean changed() {
            return !replacements.isEmpty();
        }
    }

    private record Cycle(int startIndex, List<Integer> toolIndexes, Set<String> pendingIds) {
    }

    private record Candidate(int msgIndex, ToolResultBlock block, int reclaimable, String preview) {
    }
}
