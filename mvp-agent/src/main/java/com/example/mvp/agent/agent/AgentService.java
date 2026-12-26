package com.example.mvp.agent.agent;

import com.example.mvp.agent.entity.AgentDO;
import com.example.mvp.agent.mapper.AgentMapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ClientException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * ★ 站 112（批次 B）：<b>智能体</b>的业务逻辑。
 *
 * <h3>★ 它解决什么</h3>
 * <p>原先「人设」只有两个<b>全局</b>提示词槽位 ⇒ 改一次就是改整个系统的说话方式。
 * ⇒ 引入智能体：每个智能体有自己的<b>槽位前缀</b>，
 * 槽位键 = 前缀 + 基础键（{@code refund.} + {@code system.core} = {@code refund.system.core}）
 * ⇒ 「退款助手」「物流助手」可以各有一套人设，而槽位表仍然只有一张。</p>
 *
 * <h3>★ 激活语义</h3>
 * <p>同一时刻<b>至多一个</b>激活的智能体 ⇒ 新会话用它的槽位；
 * 激活一个会把其余置 0。★ 激活后<b>对新会话立即生效</b>（装配时读库，不缓存）。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AgentService {

    /** 默认智能体 id（迁移时种下的那一行）。 */
    public static final String DEFAULT_AGENT_ID = "default";

    /** 前缀只允许小写字母 / 数字 / 下划线 / 点 / 连字符。 */
    private static final Pattern PREFIX_PATTERN = Pattern.compile("^[a-z0-9_.-]*$");

    private final AgentMapper mapper;

    public AgentService(AgentMapper mapper) {
        this.mapper = mapper;
    }

    /** 全部智能体（激活的排前面）。 */
    public List<AgentDO> list() {
        return mapper.listAll();
    }

    /** 按 id 取一个（★ 没有就返回 null）。 */
    public AgentDO find(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return mapper.findById(id);
        } catch (Exception e) {
            return null;
        }
    }

    /** 取不到就抛（★ 管理端要给出明确错误，而不是「空对象」）。 */
    public AgentDO require(String id) {
        AgentDO agent = find(id);
        if (agent == null) {
            throw new ClientException(ErrorCode.AGENT_NOT_FOUND, "智能体不存在：" + id);
        }
        return agent;
    }

    /** 当前激活的智能体（★ 没有就 null）。 */
    public AgentDO active() {
        try {
            return mapper.findActive();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 当前生效的槽位前缀。
     *
     * <p>★ 降级纪律：读不到（表不存在 / 数据库不可用 / 没有激活的）⇒ <b>返回空串</b>
     * ⇒ 运行时沿用默认那两个全局槽位 ⇒ <b>行为与加这张表之前完全一致</b>。</p>
     */
    public String activePrefix() {
        AgentDO agent = active();
        if (agent == null || agent.getPromptPrefix() == null) {
            return "";
        }
        return agent.getPromptPrefix();
    }

    /** 新建一个智能体。 */
    public AgentDO create(String name, String description, String prefix, String operator) {
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) {
            throw new ClientException(ErrorCode.AGENT_OPERATION_INVALID, "智能体名称不能为空");
        }
        String cleanPrefix = normalizePrefix(prefix);
        if (!cleanPrefix.isEmpty()) {
            AgentDO exists = mapper.findByPrefix(cleanPrefix);
            if (exists != null) {
                throw new ClientException(ErrorCode.AGENT_OPERATION_INVALID, "槽位前缀已被占用：" + cleanPrefix);
            }
        }
        AgentDO row = new AgentDO();
        row.setId("ag-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10));
        row.setName(cleanName);
        row.setDescription(description == null ? null : description.trim());
        row.setPromptPrefix(cleanPrefix);
        row.setActive(0);
        row.setCreatedBy(operator);
        mapper.insertAgent(row);
        return row;
    }

    /** 改名称与描述（★ 前缀不可改：改了等于换一套槽位，历史覆盖会留在旧前缀下）。 */
    public AgentDO update(String id, String name, String description) {
        AgentDO agent = require(id);
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) {
            throw new ClientException(ErrorCode.AGENT_OPERATION_INVALID, "智能体名称不能为空");
        }
        agent.setName(cleanName);
        agent.setDescription(description == null ? null : description.trim());
        mapper.updateAgent(agent);
        return agent;
    }

    /** 删一个（★ 激活中的不能删：否则新会话会突然没有生效的人设）。 */
    public void delete(String id) {
        AgentDO agent = require(id);
        if (agent.getActive() != null && agent.getActive() == 1) {
            throw new ClientException(ErrorCode.AGENT_OPERATION_INVALID, "这是当前激活的智能体，先激活别的再删");
        }
        mapper.deleteAgent(id);
    }

    /** 激活一个（★ 其余自动置 0；同一时刻至多一个激活）。 */
    public AgentDO activate(String id) {
        AgentDO agent = require(id);
        mapper.deactivateOthers(id);
        mapper.activate(id);
        agent.setActive(1);
        return agent;
    }

    /**
     * 规范化槽位前缀。
     *
     * <p>★ 规则：空串 = 默认智能体；非空必须<b>以 {@code .} 结尾</b>
     * ⇒ 保证「前缀 + 基础键」不会粘连（{@code refund. + system.core = refund.system.core}）。</p>
     */
    public static String normalizePrefix(String prefix) {
        if (prefix == null) {
            return "";
        }
        String value = prefix.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return "";
        }
        if (!PREFIX_PATTERN.matcher(value).matches()) {
            throw new ClientException(ErrorCode.AGENT_OPERATION_INVALID, "槽位前缀只能是小写字母、数字、下划线、点或连字符");
        }
        if (!value.endsWith(".")) {
            value = value + ".";
        }
        return value;
    }
}
