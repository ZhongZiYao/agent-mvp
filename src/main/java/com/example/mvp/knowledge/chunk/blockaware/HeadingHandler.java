package com.example.mvp.knowledge.chunk.blockaware;

import com.example.mvp.knowledge.block.HeadingBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * ★ 站 30：<b>标题处理器</b> —— 按原始 heading 级别弹栈，维护章节路径。
 *
 * <p>★ 参照 ragent 的 {@code core/chunk/blockaware/HeadingHandler}：
 * 无状态（摄取并发共用同一实例），路径由调用方持有并逐块传入。</p>
 *
 * <p>★ 为什么路径要连同<b>各级原始级别</b>一起留着：
 * 只看路径深度无法判断新标题该挂在哪一级下 —— 不以 H1 开头的文档会把同级章节层层嵌套。</p>
 */
public class HeadingHandler {

    /**
     * 章节路径连同各级的原始 heading 级别。
     *
     * @param path   章节名链（自根向下）
     * @param levels 每一级对应的 heading 级别
     */
    public record Outline(List<String> path, List<Integer> levels) {

        public static final Outline EMPTY = new Outline(List.of(), List.of());

        public Outline {
            path = path == null ? List.of() : List.copyOf(path);
            levels = levels == null ? List.of() : List.copyOf(levels);
        }
    }

    /**
     * 根据 heading 更新章节路径（入参与返回值都不可变）。
     *
     * <p>★ 弹掉同级与更深的祖先，真正的父级是最近一个级别更小的标题。</p>
     */
    public Outline update(Outline current, HeadingBlock heading) {
        Outline base = current == null ? Outline.EMPTY : current;
        if (heading == null) {
            return base;
        }
        int level = Math.max(1, heading.level());

        int keep = base.levels().size();
        while (keep > 0 && base.levels().get(keep - 1) >= level) {
            keep--;
        }

        List<String> path = new ArrayList<>(base.path().subList(0, keep));
        List<Integer> levels = new ArrayList<>(base.levels().subList(0, keep));
        path.add(heading.text() == null ? "" : heading.text());
        levels.add(level);
        return new Outline(path, levels);
    }
}
