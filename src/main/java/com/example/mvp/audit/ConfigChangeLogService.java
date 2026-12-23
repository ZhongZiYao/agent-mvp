package com.example.mvp.audit;

import com.example.mvp.dao.mapper.ConfigChangeLogMapper;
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
