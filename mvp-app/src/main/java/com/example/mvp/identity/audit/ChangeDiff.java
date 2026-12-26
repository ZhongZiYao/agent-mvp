package com.example.mvp.identity.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * ★ 站 100：<b>字段级差异</b>的计算。
 *
 * <h3>★ 为什么一句话摘要不够</h3>
 * <p>「改了退款政策」回答不了「<b>哪一句</b>改了」；
 * 「退款时效从 7 天改成 15 天」才是运营真正要问的问题。
 * ⇒ 审计要能回答「<b>哪个字段、从什么、变成了什么</b>」。</p>
 *
 * <h3>路径用 JSON Pointer 风格</h3>
 * <p>{@code /content}、{@code /metadata/source}、数组用下标 {@code /tags/0}；
 * 键名里的 {@code ~} 与 {@code /} 按规范转义（{@code ~0} / {@code ~1}）
 * ⇒ 路径可以无歧义地还原成「哪条记录的哪个字段」。</p>
 */
public final class ChangeDiff {

    private ChangeDiff() {
    }

    /**
     * 比对两个快照 ⇒ 差异列表。
     *
     * @param before 变更前（可空）
     * @param after  变更后（可空）
     * @return 每项形如 {@code {field, before, after}}；没有差异 ⇒ 空列表
     */
    public static List<Map<String, Object>> diff(Map<String, Object> before, Map<String, Object> after) {
        List<Map<String, Object>> out = new ArrayList<>();
        walk("", before == null ? Map.of() : before, after == null ? Map.of() : after, out);
        return out;
    }

    /** 递归比对。 */
    private static void walk(String path, Object before, Object after, List<Map<String, Object>> out) {
        if (before instanceof Map<?, ?> b && after instanceof Map<?, ?> a) {
            Set<String> keys = new LinkedHashSet<>();
            b.keySet().forEach(key -> keys.add(String.valueOf(key)));
            a.keySet().forEach(key -> keys.add(String.valueOf(key)));
            for (String key : keys) {
                walk(path + "/" + escape(key), b.get(key), a.get(key), out);
            }
            return;
        }
        if (before instanceof List<?> bl && after instanceof List<?> al) {
            int size = Math.max(bl.size(), al.size());
            for (int i = 0; i < size; i++) {
                walk(path + "/" + i, i < bl.size() ? bl.get(i) : null, i < al.size() ? al.get(i) : null, out);
            }
            return;
        }
        if (!Objects.equals(before, after)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("field", path.isEmpty() ? "/" : path);
            item.put("before", before);
            item.put("after", after);
            out.add(item);
        }
    }

    /** JSON Pointer 的键名转义（{@code ~} → {@code ~0}，{@code /} → {@code ~1}）。 */
    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
