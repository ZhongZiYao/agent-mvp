package com.example.mvp.agent.skill;

import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.mapper.SkillMapper;
import com.example.mvp.core.exception.ClientException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ★ 站 114（批次 C）：<b>技能（Skill）</b>的业务逻辑。
 *
 * <h3>★ 技能是什么</h3>
 * <p>一份<b>写给模型看的办事手册</b>：</p>
 * <ol>
 *   <li><b>清单</b>（名称 + 适用场景）每轮都在上下文里 ⇒ 模型知道有哪些技能、什么时候该用；</li>
 *   <li><b>正文</b>（Markdown 手册）只在模型主动调用 {@code load_skill} 时才进上下文；</li>
 *   <li>手册里勾选的<b>工具</b>在加载之前不出现给模型，加载后才解锁。</li>
 * </ol>
 *
 * <h3>★ 为什么「适用场景」必填</h3>
 * <p>模型只有这一句话来判断要不要展开手册 ⇒ 它空了，模型就永远不知道该加载哪本
 * ⇒ 手册写得再好也没用。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class SkillService {

    /** 技能标识：<b>小写字母开头</b> + 字母数字下划线（≤64）。 */
    private static final Pattern CODE_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{1,63}$");

    /** 运行期缓存有效期（毫秒）—— 清单每轮都要读，不必每次都打库。 */
    private static final long CACHE_MILLIS = 5_000L;

    private final SkillMapper mapper;
    private final ObjectMapper json = new ObjectMapper();

    private volatile List<SkillDO> enabledCache;
    private volatile long enabledCacheAt;

    public SkillService(SkillMapper mapper) {
        this.mapper = mapper;
    }

    /** 全部技能。 */
    public List<SkillDO> listAll() {
        try {
            return mapper.listAll();
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 启用的技能（★ 运行期只读这个 ⇒ 清单每轮给模型）。
     *
     * <p>★ 带 5 秒缓存：清单每轮读一次，不值得每次打库；
     * 而运营改完技能希望「尽快生效」⇒ 5 秒是个折中。</p>
     */
    public List<SkillDO> listEnabled() {
        long now = System.currentTimeMillis();
        List<SkillDO> cached = enabledCache;
        if (cached != null && now - enabledCacheAt < CACHE_MILLIS) {
            return cached;
        }
        List<SkillDO> rows;
        try {
            rows = mapper.listEnabled();
        } catch (Exception e) {
            rows = List.of();
        }
        enabledCache = rows;
        enabledCacheAt = now;
        return rows;
    }

    /** 按标识取一个（★ 没有就 null）。 */
    public SkillDO findByCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            return mapper.findByCode(code.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** 技能解锁的工具。 */
    public List<String> toolIdsOf(SkillDO skill) {
        return skill == null ? List.of() : parseArray(skill.getToolIds());
    }

    /** 新建技能。 */
    public SkillDO create(String code, String name, String description, String content,
                          List<String> toolIds, Integer sortOrder, boolean enabled, String operator) {
        String cleanCode = normalizeCode(code);
        if (findByCode(cleanCode) != null) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                    "技能标识已存在：" + cleanCode);
        }
        SkillDO row = new SkillDO();
        row.setSkillCode(cleanCode);
        row.setName(name);
        row.setDescription(description);
        row.setContent(content);
        row.setToolIds(toJson(toolIds));
        row.setSortOrder(sortOrder == null ? 0 : sortOrder);
        row.setEnabled(enabled ? 1 : 0);
        row.setUpdatedBy(operator);
        mapper.insertSkill(row);
        invalidate();
        return row;
    }

    /** 改技能（★ 标识不可改）。 */
    public SkillDO update(String code, String name, String description, String content,
                          List<String> toolIds, Integer sortOrder, Boolean enabled, String operator) {
        SkillDO row = findByCode(code);
        if (row == null) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_NOT_FOUND,
                    "技能不存在：" + code);
        }
        row.setName(name);
        row.setDescription(description);
        row.setContent(content);
        row.setToolIds(toJson(toolIds));
        row.setSortOrder(sortOrder == null ? row.getSortOrder() : sortOrder);
        if (enabled != null) {
            row.setEnabled(enabled ? 1 : 0);
        }
        row.setUpdatedBy(operator);
        mapper.updateSkill(row);
        invalidate();
        return row;
    }

    /** 删技能。 */
    public void delete(String code) {
        mapper.deleteSkill(code);
        invalidate();
    }

    /** 启用 / 停用。 */
    public SkillDO setEnabled(String code, boolean enabled) {
        SkillDO row = findByCode(code);
        if (row == null) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_NOT_FOUND,
                    "技能不存在：" + code);
        }
        row.setEnabled(enabled ? 1 : 0);
        mapper.updateSkill(row);
        invalidate();
        return row;
    }

    /**
     * 校验一份技能（★ 页面保存前先过这一关，服务端也过一遍）。
     *
     * @param knownTools 已知工具名（★ 勾了不存在的工具 ⇒ 保存时就该报错，而不是等运行时才发现）
     */
    public void validate(String code, String name, String description, String content,
                         List<String> toolIds, Set<String> knownTools) {
        String cleanCode = normalizeCode(code);
        if (!CODE_PATTERN.matcher(cleanCode).matches()) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                    "技能标识只能是小写字母开头的字母数字下划线（如 leave_apply）");
        }
        if (name == null || name.trim().isEmpty() || name.trim().length() > 64) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                    "技能名称不能为空且不超过 64 字");
        }
        if (description == null || description.trim().isEmpty() || description.trim().length() > 512) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                    "适用场景不能为空（★ 模型靠它判断什么时候该加载这本手册）");
        }
        if (content == null || content.trim().isEmpty()) {
            throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                    "技能正文不能为空");
        }
        if (toolIds != null && knownTools != null) {
            for (String tool : toolIds) {
                if (tool == null || tool.isBlank()) {
                    continue;
                }
                if (!knownTools.contains(tool.trim())) {
                    throw new ClientException(com.example.mvp.core.common.ErrorCode.AGENT_OPERATION_INVALID,
                            "工具不存在：" + tool.trim());
                }
            }
        }
    }

    /** 技能在工具面里的组名（★ 一个技能一个组）。 */
    public static String groupNameOf(String skillCode) {
        return "skill_" + skillCode;
    }

    /** 清缓存（写操作后调用）。 */
    public void invalidate() {
        enabledCache = null;
        enabledCacheAt = 0L;
    }

    private static String normalizeCode(String code) {
        return code == null ? "" : code.trim();
    }

    private List<String> parseArray(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(text, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private String toJson(List<String> values) {
        try {
            return json.writeValueAsString(values == null ? List.of() : values);
        } catch (Exception e) {
            return "[]";
        }
    }

    /** 管理端视图（★ 列表不带正文，正文只在详情里给）。 */
    public List<Map<String, Object>> listForAdmin() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SkillDO skill : listAll()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("skillCode", skill.getSkillCode());
            item.put("name", skill.getName());
            item.put("description", skill.getDescription());
            item.put("sortOrder", skill.getSortOrder());
            item.put("enabled", skill.getEnabled() != null && skill.getEnabled() == 1);
            item.put("toolIds", toolIdsOf(skill));
            item.put("updatedBy", skill.getUpdatedBy());
            item.put("updateTime", skill.getUpdateTime());
            rows.add(item);
        }
        return rows;
    }
}
