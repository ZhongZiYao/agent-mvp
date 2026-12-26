package com.example.mvp.identity.audit;

import com.example.mvp.identity.mapper.ConfigChangeLogMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 97：<b>配置变更审计</b>的写入与查询。
 *
 * <h3>★ 为什么审计写在 service 层而不是 controller 层</h3>
 * <p>同一个写操作可能有多个入口（管理台、脚本、定时任务）
 * ⇒ 记在 controller 层就会<b>漏记</b>（漏记的审计等于没有审计）
 * ⇒ ⇒ 记在真正执行写操作的那一层。</p>
 *
 * <p>★ 审计写失败<b>不许影响主流程</b>：审计是旁路（改了政策要能用、审计写失败不该把政策改失败）
 * ⇒ 异常只记日志。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ConfigChangeLogService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ConfigChangeLogService.class);

    private final ConfigChangeLogMapper mapper;

    /**
     * ★ 站 100：JSON 序列化（★ setter 注入 ⇒ 不动构造参数 ⇒ 既有测试零改动）。
     *
     * <p>没有 ObjectMapper 时用一个新的兜底 ⇒ 审计仍然能写（只是快照列写不了）。</p>
     */
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    /** ★ 站 100：注入项目自己的 ObjectMapper（配置脱敏等规则）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setObjectMapper(com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        if (objectMapper != null) {
            this.objectMapper = objectMapper;
        }
    }

    public ConfigChangeLogService(ConfigChangeLogMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 记一条变更。
     *
     * @param userId     操作人
     * @param bizType    变更对象类别
     * @param operation 操作类型
     * @param targetType 被改对象的类型
     * @param targetId   被改对象的标识
     * @param summary    一句话摘要
     * @param detail     细节（JSON 文本，可空）
     */
    public void record(String userId,
                       ConfigChangeBizType bizType,
                       ConfigChangeOperation operation,
                       String targetType,
                       String targetId,
                       String summary,
                       String detail) {
        try {
            ConfigChangeLogDO row = new ConfigChangeLogDO();
            row.setUserId(userId == null || userId.isBlank() ? "unknown" : userId);
            row.setBizType(bizType == null ? null : bizType.name());
            row.setOperation(operation == null ? null : operation.name());
            row.setTargetType(targetType);
            row.setTargetId(targetId);
            row.setSummary(summary == null ? null : truncate(summary, 500));
            row.setDetail(detail == null ? null : truncate(detail, 4000));
            mapper.insertChange(row);
        } catch (Exception e) {
            // ★ 审计写失败不许影响主流程（改了政策要能用，审计写失败不该把政策改失败）
            log.warn("[change-log] 审计写入失败（不影响主流程）：{}", e.toString());
        }
    }

    /**
     * ★ 站 100：<b>带字段级差异</b>的审计。
     *
     * <p>★ 为什么要「差异」而不是只记摘要：「改了退款政策」回答不了
     * 「<b>哪一句</b>改成什么了」⇒ 运营真正要问的是后者。</p>
     *
     * <p>★ <b>没有实质差异就不记</b>：运营点了保存但一个字没改
     * ⇒ 不该在审计里刷一条 ⇒ 否则「今天改了几次」会被噪声淹没。</p>
     *
     * @param before 变更前快照（可空）
     * @param after  变更后快照（可空）
     * @return 是否真的记了（无差异 ⇒ false）
     */
    public boolean recordWithDiff(String userId,
                                  ConfigChangeBizType bizType,
                                  ConfigChangeOperation operation,
                                  String targetType,
                                  String targetId,
                                  String summary,
                                  String detail,
                                  java.util.Map<String, Object> before,
                                  java.util.Map<String, Object> after) {
        try {
            java.util.List<java.util.Map<String, Object>> diff = ChangeDiff.diff(before, after);
            if (diff.isEmpty()) {
                // ★ 没有实质变化 ⇒ 不记（审计要的是「发生了什么」，不是「有人点了保存」）
                return false;
            }
            ConfigChangeLogDO row = new ConfigChangeLogDO();
            row.setUserId(userId == null || userId.isBlank() ? "unknown" : userId);
            row.setBizType(bizType == null ? null : bizType.name());
            row.setOperation(operation == null ? null : operation.name());
            row.setTargetType(targetType);
            row.setTargetId(targetId);
            row.setSummary(summary == null ? null : truncate(summary, 500));
            row.setDetail(detail == null ? null : truncate(detail, 4000));
            row.setBeforeSnapshot(toJson(before));
            row.setAfterSnapshot(toJson(after));
            row.setChangeDiff(toJson(diff));
            mapper.insertChange(row);
            return true;
        } catch (Exception e) {
            // ★ 与 record 同一纪律：审计写失败不许影响主流程
            log.warn("[change-log] 带差异的审计写入失败（不影响主流程）：{}", e.toString());
            return false;
        }
    }

    /** 对象 ⇒ JSON 文本（失败返回 null，不抛）。 */
    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    /** 分页查询（管理台用；管理员看全量）。 */
    public Map<String, Object> page(int limit, int offset, String bizType, String userId) {
        int size = limit <= 0 ? 20 : Math.min(limit, 200);
        int from = offset <= 0 ? 0 : offset;
        List<ConfigChangeLogDO> rows = mapper.page(size, from, blankToNull(bizType), blankToNull(userId));
        long total = mapper.count(blankToNull(bizType), blankToNull(userId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows.stream().map(ConfigChangeLogService::toView).toList());
        out.put("total", total);
        out.put("limit", size);
        out.put("offset", from);
        out.put("口径", "分母 = 符合过滤条件的变更总条数；管理员看【全量】（已绕过用户范围过滤）");
        return out;
    }

    /** 一行 ⇒ 给人看的视图（枚举名 + 中文标签）。 */
    private static Map<String, Object> toView(ConfigChangeLogDO row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.getId());
        item.put("userId", row.getUserId());
        item.put("bizType", row.getBizType());
        item.put("bizLabel", labelOf(ConfigChangeBizType.class, row.getBizType()));
        item.put("operation", row.getOperation());
        item.put("operationLabel", labelOf(ConfigChangeOperation.class, row.getOperation()));
        item.put("targetType", row.getTargetType());
        item.put("targetId", row.getTargetId());
        item.put("summary", row.getSummary());
        item.put("detail", row.getDetail());
        // ★ 站 100：变更前 / 变更后 / 字段级差异（JSON 文本，前端按字段渲染差异表）
        item.put("beforeSnapshot", row.getBeforeSnapshot());
        item.put("afterSnapshot", row.getAfterSnapshot());
        item.put("changeDiff", row.getChangeDiff());
        item.put("createTime", row.getCreateTime());
        return item;
    }

    private static String labelOf(Class<? extends Enum<?>> type, String name) {
        if (name == null) {
            return null;
        }
        for (Enum<?> value : type.getEnumConstants()) {
            if (value.name().equals(name)) {
                if (value instanceof ConfigChangeBizType biz) {
                    return biz.label();
                }
                if (value instanceof ConfigChangeOperation op) {
                    return op.label();
                }
            }
        }
        return name;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}
