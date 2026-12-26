package com.example.mvp.business.order;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.UrgeRequestDO;
import com.example.mvp.business.mapper.OrderMapper;
import com.example.mvp.business.mapper.UrgeRequestMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.core.context.CurrentUserContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 订单动作服务（站 51，对齐生产级客服系统的 {@code OrderBackend} 的
 * {@code modifyAddress} / {@code cancelOrder} / {@code urgeShipment}）。
 *
 * <h3>⚠️ 一条纪律贯穿本类：<b>只在本平台改状态 / 登记记录，不触发任何外部渠道</b></h3>
 * <ul>
 *   <li>改地址 ⇒ 只改本平台的 {@code receiver_address}，<b>不通知仓库、不改快递单</b>；</li>
 *   <li>取消订单 ⇒ 只把订单置为已取消，<b>不调用任何支付渠道做退款</b>；</li>
 *   <li>催发货 ⇒ 只登记一条请求，<b>不改订单状态</b>。</li>
 * </ul>
 * <p>「受理 ≠ 获批 ≠ 到账」：取消订单后钱退没退、什么时候退，
 * 本系统<b>不知道也不承诺</b> —— 工具描述与返回文案都要把这句话写进模型能看见的地方。</p>
 *
 * <h3>为什么归属校验复用 {@link OrderService}</h3>
 * <p>{@code OrderService#queryByOrderNo(orderNo, userId)} 已经按 {@code (order_no, user_id)}
 * 一起过滤，且「不存在」与「不是你的」返回同一句话（不泄露订单是否存在）。
 * <b>不复用它就等于要再实现一遍越权防护</b> —— 这类「顺手再写一遍」是越权漏洞的常见来源。
 * 所以本类只做「动作」与「状态闸」，归属判定一律走 {@code OrderService}。</p>
 *
 * <h3>为什么闸门在代码里而不是在提示词里</h3>
 * <p>「仅售中可改 / 仅未发货可取消」写在工具描述里是给模型看的<b>提示</b>；
 * 真正的拒绝在这个类里做。模型跳步调用会被拒，返回的拒绝原因还会被它如实转述给用户。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class OrderActionService {

    /** 未发货（售中）状态 —— 只有这些状态允许改址 / 取消 / 催发货。 */
    static final Set<String> UNSHIPPED_STATUSES = Set.of("PENDING_PAYMENT", "PAID");

    /** 取消后的订单状态。 */
    public static final String STATUS_CANCELLED = "CANCELLED";

    /** 催发货单号前缀（UR + 时间戳 + 3 位随机）。 */
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 订单写入端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface OrderUpdate {

        /**
         * 改收货地址。
         *
         * @param orderNo   订单号
         * @param userId    用户标识（数据范围）
         * @param newAddress 新收货地址
         * @return 影响行数
         */
        int updateAddress(String orderNo, String userId, String newAddress);

        /**
         * 改订单状态。
         *
         * @param orderNo 订单号
         * @param userId  用户标识（数据范围）
         * @param status  目标状态
         * @return 影响行数
         */
        int updateStatus(String orderNo, String userId, String status);
    }

    /** 催发货登记端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface UrgeInsert {

        /**
         * 登记一条催发货请求。
         *
         * @param row 请求行
         */
        void insert(UrgeRequestDO row);
    }

    private final OrderService orderService;
    private final OrderUpdate update;
    private final UrgeInsert insert;

    @Autowired
    public OrderActionService(OrderService orderService,
                              OrderMapper orderMapper,
                              UrgeRequestMapper urgeRequestMapper) {
        this(orderService, new OrderUpdate() {
            @Override
            public int updateAddress(String orderNo, String userId, String newAddress) {
                if (orderMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单动作服务不可用（数据库未配置）");
                }
                // ⚠️ 用 UpdateWrapper 而不是实体：receiver_address 列在 V13 才加到 cs_order 上，
                //    而 OrderPO 没有对应字段（PO 不动 ⇒ 不给既有 PO 塞业务字段）。
                //    条件里同时带 order_no 与 user_id —— 与 OrderService 同一数据范围口径。
                return orderMapper.update(null, new UpdateWrapper<OrderPO>()
                        .set("receiver_address", newAddress)
                        .set("update_time", LocalDateTime.now())
                        .eq("order_no", orderNo)
                        .eq("user_id", userId));
            }

            @Override
            public int updateStatus(String orderNo, String userId, String status) {
                if (orderMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单动作服务不可用（数据库未配置）");
                }
                return orderMapper.update(null, new UpdateWrapper<OrderPO>()
                        .set("status", status)
                        .set("update_time", LocalDateTime.now())
                        .eq("order_no", orderNo)
                        .eq("user_id", userId));
            }
        }, urgeRequestMapper == null ? row -> {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "催发货登记不可用（数据库未配置）");
        } : urgeRequestMapper::insert);
    }

    /** 单测用：直接给写入实现。 */
    public OrderActionService(OrderService orderService, OrderUpdate update, UrgeInsert insert) {
        this.orderService = orderService;
        this.update = update;
        this.insert = insert;
    }

    /** 催发货单号：UR + 时间戳 + 3 位随机（与订单号/退款单号同一形状）。 */
    static String nextUrgeNo() {
        int salt = ThreadLocalRandom.current().nextInt(100, 1000);
        return "UR" + LocalDateTime.now().format(NO_FMT) + salt;
    }

    /**
     * 售中改收货地址。
     *
     * @param orderNo    订单号
     * @param userId     当前用户（来自已鉴权身份）
     * @param newAddress 新的完整收货地址
     * @throws ClientException 订单不存在（含「不是你的」）、或订单已发货不允许改
     */
    public void modifyAddress(String orderNo, String userId, String newAddress) {
        OrderPO order = requireUnshipped(orderNo, userId, "修改收货地址");
        int rows = write(userId, () -> update.updateAddress(order.getOrderNo(), userId, newAddress));
        if (rows <= 0) {
            // 走到这里说明「归属查得到、但更新没命中」——多半是并发被别人改了。
            // 如实说失败，不假装成功。
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "收货地址未更新成功，请稍后再试或转人工处理");
        }
    }

    /**
     * 售中取消订单 —— <b>只置状态，不退钱</b>。
     *
     * <p>⚠️ {@code cs_order} 没有「取消原因」列，本批也不改它的表结构，
     * 所以 {@code reason} 只在答复里回显，<b>不落库</b>。
     * 要留痕就得另建取消申请单（那是退款域的活，不在本服务范围内）。</p>
     *
     * @param orderNo 订单号
     * @param userId  当前用户（来自已鉴权身份）
     * @param reason  取消原因（可空，只回显）
     * @throws ClientException 订单不存在、或订单已发货不允许取消
     */
    public void cancelOrder(String orderNo, String userId, String reason) {
        OrderPO order = requireUnshipped(orderNo, userId, "取消订单");
        int rows = write(userId, () -> update.updateStatus(order.getOrderNo(), userId, STATUS_CANCELLED));
        if (rows <= 0) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单未取消成功，请稍后再试或转人工处理");
        }
    }

    /**
     * 登记一条催发货请求 —— <b>不改订单状态</b>。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（来自已鉴权身份）
     * @return 登记好的请求行（含催发货单号）
     * @throws ClientException 订单不存在、或订单已发货（无需催）
     */
    public UrgeRequestDO urgeShipment(String orderNo, String userId) {
        OrderPO order = requireUnshipped(orderNo, userId, "催发货");
        UrgeRequestDO row = new UrgeRequestDO();
        row.setUrgeNo(nextUrgeNo());
        row.setOrderNo(order.getOrderNo());
        row.setUserId(userId);
        row.setStatus("PENDING");
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        write(userId, () -> {
            insert.insert(row);
            return 1;
        });
        return row;
    }

    /**
     * 取订单并校验「未发货」这一前置条件。
     *
     * <p>归属校验走 {@link OrderService#queryByOrderNo(String, String)} ——
     * 查不到时它抛「订单不存在」，<b>不区分「没有这个订单」与「有但不是你的」</b>。</p>
     *
     * @param orderNo 订单号
     * @param userId  当前用户
     * @param action  动作名（用于拼拒绝原因）
     * @return 订单
     */
    private OrderPO requireUnshipped(String orderNo, String userId, String action) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "订单动作缺少用户标识（身份上下文未建立）");
        }
        // ⚠️ orderNo 原样传下去：OrderService 内部自己判空 + trim，
        //    在这里先 trim 会在 orderNo 为 null 时直接 NPE（而不是给出「订单号为空」）。
        OrderPO order = orderService.queryByOrderNo(orderNo, userId);
        String status = order.getStatus();
        if (!UNSHIPPED_STATUSES.contains(status)) {
            throw new ClientException(ErrorCode.ORDER_STATUS_INVALID,
                    "订单 " + order.getOrderNo() + " 当前状态为「" + orderService.describeStatus(order)
                            + "」，仅未发货（售中）的订单可以" + action);
        }
        return order;
    }

    /**
     * 在<b>本次操作认定的身份</b>下执行写操作。
     *
     * <p>为什么要显式带身份：DAO 层的用户范围拦截器按<b>当前线程</b>的身份补
     * {@code AND user_id = ?}。Agent 跑在 {@code boundedElastic} 上，
     * 线程身份未必已经还原 ⇒ 这里显式带上 service 层刚校验过的那个 userId，
     * 让两层过滤条件指向同一行 —— <b>口径一致才叫双保险</b>。
     * （若让两层各用各的身份，可能出现「service 查得到、DAO 过滤不到」的静默 0 行。）</p>
     *
     * <p>⚠️ 这个身份来自<b>已鉴权上下文</b>（RuntimeContext → Service），
     * 不是模型给的参数 —— 模型是被用户话术影响的。</p>
     */
    private int write(String userId, java.util.function.Supplier<Integer> action) {
        return CurrentUserContext.callWith(userId, action::get);
    }
}
