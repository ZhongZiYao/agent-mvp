package com.example.mvp.service;

import com.example.mvp.dao.entity.OrderPO;
import com.example.mvp.dao.mapper.OrderMapper;
import com.example.mvp.exception.ClientException;
import com.example.mvp.common.ErrorCode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 订单服务 —— <b>业务逻辑</b>。
 *
 * <p><b>分层纪律</b>：工具（{@code OrderTools}）只负责「把模型的话转成服务调用」，
 * <b>业务规则一律在 service 里</b>。
 * 理由：工具是「给模型看的接口」，service 是「给代码看的接口」——
 * 两者的调用方不同、演进节奏不同，混在一起就会出现「改工具时顺手改了业务规则」。</p>
 *
 * <h3>★ 站 7：为什么本类是「条件创建」的</h3>
 * <p>初版它是普通的 {@code @Service}，工厂用
 * {@code ObjectProvider<OrderService>.getIfAvailable()} 拿它，
 * 拿不到就降级。但实测发现<b>这条降级路径根本不可达</b> ——
 * {@code @Service} 无条件注册，Bean 永远存在，
 * {@code getIfAvailable()} 永远返回非 null。
 * <b>「看起来有降级、实际永远走不到」比「没有降级」更危险</b>：
 * 它让人以为「没数据库也能跑」是成立的。</p>
 *
 * <p><b>现在的做法</b>：本类加 {@code @ConditionalOnProperty}，
 * <b>只有配置了数据源才注册</b> ⇒ 没有数据源时 Bean 真的不存在 ⇒
 * 工厂的 {@code getIfAvailable()} 才真的返回 null ⇒ 降级路径<b>可达</b>。</p>
 *
 * <p><b>⚠️ 一个必须处理的现实问题</b>：本服务依赖 MySQL，
 * 而<b>单测与本地默认环境不连数据库</b>。所以：
 * <ol>
 *   <li>本类在「数据源开关打开」时才注册 —— 开关默认关闭 ⇒ 默认形态零外部依赖；</li>
 *   <li>查询不到订单时抛 {@link ClientException}（业务错误，4xx 语义），
 *       而不是返回 null 让上层自己判 ——
 *       <b>让错误在产生处就带着正确的语义</b>。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class OrderService {

    private final OrderMapper orderMapper;

    public OrderService(OrderMapper orderMapper) {
        this.orderMapper = orderMapper;
    }

    /**
     * 按订单号查订单。
     *
     * @param orderNo 订单号
     * @return 订单 PO
     * @throws ClientException 订单不存在时抛出
     */
    public OrderPO queryByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法查询");
        }
        if (orderMapper == null) {
            // ⚠️ Mapper 未注入 = 数据库没配好 —— 这是【部署问题】不是【用户问题】，
            //    所以用 ServerException 而不是 ClientException。
            throw new com.example.mvp.exception.ServiceException(
                    ErrorCode.INTERNAL_ERROR, "订单服务不可用（数据库未配置）");
        }
        OrderPO order = orderMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OrderPO>()
                        .eq(OrderPO::getOrderNo, orderNo.trim()));
        if (order == null) {
            throw new ClientException(ErrorCode.ORDER_NOT_FOUND, "订单不存在：" + orderNo);
        }
        return order;
    }

    /**
     * 把订单状态翻译成人话 —— <b>业务规则在这一层，不在工具里</b>。
     *
     * <p>对照 agent-mvp 之前那版 {@code OrderTools}：它按订单号末位判断状态
     * （{@code endsWith("1")} ⇒ 已发货）—— 那是<b>假数据</b>，
     * 换成真表之后这条逻辑必须删掉，否则会出现「查了真表却按末位编状态」。</p>
     */
    public String describeStatus(OrderPO order) {
        String status = order.getStatus();
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case "PENDING_PAYMENT" -> "待付款";
            case "PAID" -> "已付款，等待仓库发货";
            case "SHIPPED" -> "已发货，预计明天送达";
            case "COMPLETED" -> "已完成";
            case "REFUNDED" -> "已退款，退款金额将在 3 个工作日内原路返回";
            default -> "状态未知（" + status + "）";
        };
    }
}
