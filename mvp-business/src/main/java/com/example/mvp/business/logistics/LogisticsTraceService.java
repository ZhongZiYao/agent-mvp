package com.example.mvp.business.logistics;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.LogisticsTracePO;
import com.example.mvp.business.mapper.LogisticsTraceMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ★ 站 14：物流轨迹服务 —— 工具 {@code query_logistics_trace} 的业务实现。
 *
 * <p><b>分层纪律与 {@code OrderService} 一致</b>：工具只负责「把模型的话转成服务调用」，
 * 业务规则（数据范围、排序、异常语义）一律在这里。</p>
 *
 * <p><b>为什么轨迹查询也要带 userId</b>：轨迹是订单的属性，但表里刻意冗余了
 * {@code user_id}，为的是让 DAO 层的用户范围拦截器（站 11 阶段 C）也能兜底；
 * service 这一层<b>显式写</b>，两层都生效才是真正的双保险。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class LogisticsTraceService {

    /** 查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface TraceQuery {

        /**
         * 按订单号 + 用户标识查轨迹节点（按 seq 升序）。
         *
         * @param orderNo 订单号
         * @param userId  用户标识（数据范围）
         * @return 轨迹节点；没有轨迹时为空列表
         */
        List<LogisticsTracePO> findByOrderNo(String orderNo, String userId);
    }

    private final TraceQuery query;

    @Autowired
    public LogisticsTraceService(LogisticsTraceMapper mapper) {
        this((orderNo, userId) -> {
            if (mapper == null) {
                throw new ServiceException(ErrorCode.INTERNAL_ERROR, "物流服务不可用（数据库未配置）");
            }
            return mapper.selectList(new LambdaQueryWrapper<LogisticsTracePO>()
                    .eq(LogisticsTracePO::getOrderNo, orderNo)
                    // ★ 数据范围 —— 与 DAO 层拦截器双保险
                    .eq(LogisticsTracePO::getUserId, userId)
                    .orderByAsc(LogisticsTracePO::getSeq));
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public LogisticsTraceService(TraceQuery query) {
        this.query = query;
    }

    /**
     * 查订单的物流轨迹。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（来自已鉴权身份）
     * @return 轨迹节点（按序号升序）；<b>没有轨迹时返回空列表</b>
     *         —— 「没有轨迹」是正常业务状态（订单还没发货），不是异常
     * @throws ClientException  订单号为空
     * @throws ServiceException 身份上下文缺失
     */
    public List<LogisticsTracePO> queryTrace(String orderNo, String userId) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法查询物流");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "物流查询缺少用户标识（身份上下文未建立）");
        }
        return query.findByOrderNo(orderNo.trim(), userId);
    }
}
