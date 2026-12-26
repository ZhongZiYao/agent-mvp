package com.example.mvp.business.order;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.mapper.OrderMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * 订单服务 —— <b>业务逻辑</b>。
 *
 * <p><b>分层纪律</b>：工具（{@code OrderTools}）只负责「把模型的话转成服务调用」，
 * <b>业务规则一律在 service 里</b>。
 * 理由：工具是「给模型看的接口」，service 是「给代码看的接口」——
 * 两者的调用方不同、演进节奏不同，混在一起就会出现「改工具时顺手改了业务规则」。</p>
 *
 * <h3>★ 站 11：用户级数据范围（本类最重要的变化）</h3>
 * <p>改造前 {@code queryByOrderNo} <b>只按订单号查</b>：
 * 任何登录用户报出别人的订单号都能查到别人的订单 —— 这是水平越权。
 * 现在查询<b>必须带 userId</b>，且 SQL 里同时按 {@code order_no} 与 {@code user_id} 过滤。</p>
 *
 * <p><b>⚠️ 查不到时统一说「订单不存在」</b>，不区分「没有这个订单」与「有但不是你的」——
 * 否则就变成了一个「订单号是否存在」的枚举 oracle。
 * 这条与 {@code SessionController} 里会话归属校验的处理方式一致
 * （不泄露「存在」这件事）。</p>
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
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class OrderService {

    /**
     * 查询端口 —— <b>生产用 MyBatis-Plus，单测用假实现</b>。
     *
     * <p>为什么不让 service 直接依赖 {@code OrderMapper}：本项目的测试纪律是
     * 「不联网、不烧 token、零外部依赖」，而 {@code BaseMapper} 有几十个方法，
     * 手写假实现不现实（引入 Mockito 又多一个依赖）。
     * 把「查什么」收成一个窄接口，测试就能断言<b>「查询确实带上了 userId」</b> ——
     * 这正是本次修复的验收点。</p>
     */
    public interface OrderQuery {

        /**
         * 按订单号 + 用户标识查。
         *
         * @param orderNo 订单号
         * @param userId  用户标识（数据范围）
         * @return 订单；不属于该用户时为空
         */
        Optional<OrderPO> find(String orderNo, String userId);

        /**
         * ★ 站 14：列当前用户的订单（时间倒序）。
         *
         * <p><b>为什么是 default 方法</b>：本接口在站 11 是「单方法」的函数式接口，
         * 十几处测试用 lambda 构造它。加一个 default 方法既能让新能力接进来，
         * 又<b>不会把站 11 的那些 lambda 变成编译错误</b> ——
         * 「改一处、动全身」是站 7 就记下的反面教材。</p>
         *
         * @param userId 用户标识（数据范围，<b>必填</b>）
         * @param status 订单状态；为空表示不限
         * @param limit  最多返回几条
         */
        default List<OrderPO> list(String userId, String status, int limit) {
            return List.of();
        }
    }

    private final OrderQuery query;

    /**
     * Spring 注入用：把 MyBatis-Plus 的查询包成窄接口。
     *
     * <p>⚠️ <b>必须显式标 {@code @Autowired}</b>：本类有【两个】构造器
     * （这个 + 下面那个给单测用的包级构造），Spring 不会自动选
     * （4.3 之后只有「恰好一个构造器」才自动注入），否则启动直接失败：
     * {@code Failed to instantiate [OrderService]: No default constructor found}。
     * —— 与 {@code MvpAgentFactory} 注释里记的是同一个坑。</p>
     */
    @Autowired
    public OrderService(OrderMapper orderMapper) {
        this(new OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                if (orderMapper == null) {
                    // ⚠️ Mapper 未注入 = 数据库没配好 —— 这是【部署问题】不是【用户问题】，
                    //    所以用 ServiceException 而不是 ClientException。
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(orderMapper.selectOne(
                        new LambdaQueryWrapper<OrderPO>()
                                .eq(OrderPO::getOrderNo, orderNo)
                                // ★ 站 11：数据范围 —— 没有这一行就是水平越权
                                .eq(OrderPO::getUserId, userId)));
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                if (orderMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单服务不可用（数据库未配置）");
                }
                LambdaQueryWrapper<OrderPO> wrapper = new LambdaQueryWrapper<OrderPO>()
                        // ★ 数据范围：没有这一行就是水平越权（与 find 同一口径）
                        .eq(OrderPO::getUserId, userId)
                        .orderByDesc(OrderPO::getCreateTime)
                        .last("LIMIT " + Math.max(1, Math.min(limit, 20)));
                if (status != null && !status.isBlank()) {
                    wrapper.eq(OrderPO::getStatus, status);
                }
                return orderMapper.selectList(wrapper);
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public OrderService(OrderQuery query) {
        this.query = query;
    }

    /**
     * ★ 站 11：按订单号 + 用户标识查订单（<b>用户级数据范围</b>）。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（来自已鉴权身份，<b>不是</b>请求体或模型给的参数）
     * @return 订单 PO
     * @throws ClientException  订单号为空、或订单不存在（含「存在但不属于该用户」）
     * @throws ServiceException 身份上下文缺失（不该发生，发生了就是装配问题）
     */
    public OrderPO queryByOrderNo(String orderNo, String userId) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法查询");
        }
        if (userId == null || userId.isBlank()) {
            // 身份上下文没建立 ⇒ 宁可失败也不能退化回「不带范围的全表查」
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单查询缺少用户标识（身份上下文未建立）");
        }
        return query.find(orderNo.trim(), userId)
                // ⚠️ 「不存在」与「不是你的」返回同一句 —— 不泄露订单是否存在
                .orElseThrow(() -> new ClientException(ErrorCode.ORDER_NOT_FOUND, "订单不存在：" + orderNo));
    }

    /**
     * ★ 站 14：列当前用户的订单（时间倒序，最多 {@code limit} 条）。
     *
     * <p><b>数据范围与 {@link #queryByOrderNo} 同一口径</b>：只按 userId 过滤，
     * 不存在「别人的订单混进来」的可能。{@code status} 为空表示不限状态。</p>
     *
     * @param userId 当前用户（来自已鉴权身份）
     * @param status 订单状态；可为空
     * @param limit  最多返回几条（1~20）
     * @return 订单列表；没有订单时为空列表（<b>不是异常</b> —— 「没有订单」是正常业务状态）
     */
    public List<OrderPO> listMyOrders(String userId, String status, int limit) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单查询缺少用户标识（身份上下文未建立）");
        }
        int safeLimit = Math.max(1, Math.min(limit, 20));
        return query.list(userId, status == null || status.isBlank() ? null : status.trim(), safeLimit);
    }

    /**
     * 把订单状态翻译成人话 —— <b>业务规则在这一层，不在工具里</b>。
     *
     * <p><b>★ 站 14 的修正</b>：改造前这里带着两句<b>编造的承诺</b> ——
     * 「预计明天送达」和「退款金额将在 3 个工作日内原路返回」。
     * 前者没有任何数据支撑，后者是政策（应当由 {@code search_policy} 带着来源回答）。
     * <b>状态描述只说状态，不说时效与承诺</b>：客服场景里最贵的幻觉不是答错，是承诺做不到的事。</p>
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
            case "SHIPPED" -> "已发货";
            case "COMPLETED" -> "已完成";
            case "REFUNDED" -> "已退款";
            // ★ 站 50：售中取消会写 CANCELLED（只在本平台置状态，不调支付渠道）
            case "CANCELLED" -> "已取消";
            default -> "状态未知（" + status + "）";
        };
    }
}
