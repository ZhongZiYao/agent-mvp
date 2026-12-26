package com.example.mvp.business.product;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.CouponDO;
import com.example.mvp.business.entity.ProductDO;
import com.example.mvp.business.entity.ProductSkuDO;
import com.example.mvp.business.entity.UserCouponDO;
import com.example.mvp.business.mapper.CouponMapper;
import com.example.mvp.business.mapper.ProductMapper;
import com.example.mvp.business.mapper.ProductSkuMapper;
import com.example.mvp.business.mapper.UserCouponMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 售前商品域服务 —— 商品 / 推荐 / 库存 / 优惠的<b>业务实现</b>（对齐生产级客服系统的 {@code ProductBackend}）。
 *
 * <h3>★ 本域全是只读</h3>
 * <p>售前导购<b>不该产生任何副作用</b>：查商品不建单、不占库存、不发券。
 * 所以本类<b>没有写入口</b>，四个工具全都只读。</p>
 *
 * <h3>★ 三条「不编造」的口径写在代码里，不只写在提示词里</h3>
 * <ol>
 *   <li><b>商品参数只报库里登记的</b>：{@code params} 里没写的规格，
 *       答复里就不出现 —— 售前最贵的幻觉是「按同类商品推测参数」；
 *       这一点与生产级客服系统的 mock 相反（那边直接返回一段写死的话术）。</li>
 *   <li><b>库存只报数，不报时效</b>：{@code stock=0} 就是「当前无货」，
 *       <b>不给预计到货日期</b> —— 到货排期在仓库系统里，本服务查不到；
 *       生产级客服系统的 mock 里那句「24 小时内发货 / 预计 3 天后补货」就是编造的时效，本项目<b>刻意不抄</b>。</li>
 *   <li><b>优惠只报券面登记值</b>：门槛与券面额来自券的登记，
 *       <b>是否可用、实际减多少以结算页为准</b> —— 不承诺优惠金额、不算最终到手价。</li>
 * </ol>
 *
 * <h3>★ 数据范围</h3>
 * <p>商品与库存是<b>公共数据</b>（不按用户过滤）；
 * <b>用户持有的券是用户级数据</b>（{@code cs_user_coupon}），
 * 查询端口签名里就带 {@code userId}，且服务层<b>再挡一次</b>
 * —— 口径落在代码里，而不是只靠 SQL 那一行。</p>
 *
 * <h3>★ 分层纪律</h3>
 * <p>工具（{@code ProductTools}）只负责「把模型的话转成服务调用」，
 * <b>业务规则与措辞一律在 service 里</b> ——
 * 与 {@code OrderService} / {@code RefundService} 同一口径。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ProductService {

    /** 商品在售状态。 */
    static final String ON_SALE = "ON_SALE";

    /** 券模板：已启用（时间窗另判）。 */
    static final String COUPON_ACTIVE = "ACTIVE";

    /** 用户券：未使用。 */
    static final String USER_COUPON_UNUSED = "UNUSED";

    /** 推荐条数上限（模型要 999 条时夹到这里，不拒绝 —— 见 {@code ToolParamValidator#clampLimit} 的取舍）。 */
    static final int MAX_RECOMMEND = 5;

    /** 关键词最多拆几个词元。 */
    private static final int MAX_TOKENS = 5;

    /** 单个词元最长长度（防超长关键词把 ILIKE 变成全表扫）。 */
    private static final int MAX_TOKEN_LEN = 20;

    /** 优惠列表最多列几条（券很多时不让工具结果爆掉）。 */
    private static final int MAX_COUPON_LINES = 10;

    /** 时间展示格式（券的生效/失效时间）。 */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 商品查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface ProductQuery {

        /** 按商品号查（商品是公共数据，<b>不带 userId</b>）。 */
        Optional<ProductDO> findByProductNo(String productNo);

        /**
         * 按词元召回<b>候选</b>商品（宽召回）。
         *
         * <p><b>为什么是「候选」而不是「结果」</b>：本服务会在代码里
         * <b>再判一次字面命中</b>（名称 / 类目是否真的含这个词元），
         * 最终返回什么以代码为准 —— SQL 侧的召回只是把候选缩小到可枚举的范围。</p>
         *
         * @param tokens 已清洗的词元（不含控制字符；大小写已归一）
         * @param limit  最多取几条候选
         */
        List<ProductDO> searchCandidates(List<String> tokens, int limit);
    }

    /** SKU / 库存端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface SkuQuery {

        /** 某商品的全部规格（价格与库存挂在规格上）。 */
        List<ProductSkuDO> listByProductNo(String productNo);

        /**
         * 批量查多个商品的规格（推荐列表用，避免 N+1 查询）。
         *
         * <p>默认实现返回空列表：单测里不关心价格时不用每个用例都写一遍。</p>
         */
        default List<ProductSkuDO> listByProductNos(List<String> productNos) {
            return List.of();
        }
    }

    /** 优惠端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface CouponQuery {

        /** 按状态取券模板（<b>时间窗由服务层判定</b>，SQL 只按状态过滤）。 */
        List<CouponDO> listByStatus(String status);

        /**
         * 取某用户持有的券（<b>数据范围</b>：按 userId 过滤）。
         *
         * @param userId 用户标识（来自已鉴权身份，不是模型给的参数）
         * @param status 用户券状态（UNUSED / USED / EXPIRED）
         */
        List<UserCouponDO> listUserCoupons(String userId, String status);
    }

    private final ProductQuery productQuery;
    private final SkuQuery skuQuery;
    private final CouponQuery couponQuery;

    /**
     * Spring 注入用：把四个 MyBatis-Plus Mapper 包成三个窄接口。
     *
     * <p>⚠️ <b>必须显式标 {@code @Autowired}</b>：本类有两个构造器
     * （这个 + 下面那个给单测用的包级构造），Spring 不会自动选，
     * 否则启动直接失败 —— 与 {@code OrderService} 同一个坑。</p>
     */
    @Autowired
    public ProductService(ProductMapper productMapper,
                          ProductSkuMapper skuMapper,
                          CouponMapper couponMapper,
                          UserCouponMapper userCouponMapper) {
        this(new ProductQuery() {
            @Override
            public Optional<ProductDO> findByProductNo(String productNo) {
                if (productMapper == null) {
                    // ⚠️ Mapper 未注入 = 数据库没配好 —— 这是【部署问题】不是【用户问题】
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "商品服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(productMapper.selectOne(new LambdaQueryWrapper<ProductDO>()
                        .eq(ProductDO::getProductNo, productNo)));
            }

            @Override
            public List<ProductDO> searchCandidates(List<String> tokens, int limit) {
                if (productMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "商品服务不可用（数据库未配置）");
                }
                if (tokens == null || tokens.isEmpty()) {
                    return List.of();
                }
                // ⚠️ 用 ILIKE 而不是 LIKE：商品名里混着英文（Pro / Air），
                // 用户打的大小写不该影响命中 —— SQL 侧与代码侧的「字面匹配」口径必须一致，
                // 否则会出现「SQL 召回了、代码又判不命中」的空结果。
                StringBuilder fragment = new StringBuilder();
                List<Object> patterns = new ArrayList<>();
                for (int i = 0; i < tokens.size(); i++) {
                    if (i > 0) {
                        fragment.append(" OR ");
                    }
                    fragment.append("(name ILIKE {").append(i).append("} OR category ILIKE {").append(i).append("})");
                    patterns.add(likePattern(tokens.get(i)));
                }
                LambdaQueryWrapper<ProductDO> wrapper = new LambdaQueryWrapper<ProductDO>()
                        // 下架商品不进推荐 —— 推荐一个买不到的商品没有意义
                        .eq(ProductDO::getStatus, ON_SALE)
                        .apply(fragment.toString(), patterns.toArray())
                        .last("LIMIT " + Math.max(1, Math.min(limit, 100)));
                return productMapper.selectList(wrapper);
            }
        }, new SkuQuery() {
            @Override
            public List<ProductSkuDO> listByProductNo(String productNo) {
                if (skuMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "商品服务不可用（数据库未配置）");
                }
                return skuMapper.selectList(new LambdaQueryWrapper<ProductSkuDO>()
                        .eq(ProductSkuDO::getProductNo, productNo)
                        .orderByAsc(ProductSkuDO::getSkuNo));
            }

            @Override
            public List<ProductSkuDO> listByProductNos(List<String> productNos) {
                if (skuMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "商品服务不可用（数据库未配置）");
                }
                if (productNos == null || productNos.isEmpty()) {
                    return List.of();
                }
                return skuMapper.selectList(new LambdaQueryWrapper<ProductSkuDO>()
                        .in(ProductSkuDO::getProductNo, productNos)
                        .orderByAsc(ProductSkuDO::getSkuNo));
            }
        }, new CouponQuery() {
            @Override
            public List<CouponDO> listByStatus(String status) {
                if (couponMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "优惠服务不可用（数据库未配置）");
                }
                return couponMapper.selectList(new LambdaQueryWrapper<CouponDO>()
                        .eq(CouponDO::getStatus, status)
                        .orderByDesc(CouponDO::getThreshold));
            }

            @Override
            public List<UserCouponDO> listUserCoupons(String userId, String status) {
                if (userCouponMapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "优惠服务不可用（数据库未配置）");
                }
                return userCouponMapper.selectList(new LambdaQueryWrapper<UserCouponDO>()
                        // ★ 数据范围：用户券是用户级数据，这一行少了就是水平越权
                        .eq(UserCouponDO::getUserId, userId)
                        .eq(UserCouponDO::getStatus, status)
                        .orderByDesc(UserCouponDO::getObtainedAt));
            }
        });
    }

    /** 单测用：直接给三个端口的实现。 */
    public ProductService(ProductQuery productQuery, SkuQuery skuQuery, CouponQuery couponQuery) {
        this.productQuery = productQuery;
        this.skuQuery = skuQuery;
        this.couponQuery = couponQuery;
    }

    // ── 商品详情 ────────────────────────────────────────────────────────────

    /**
     * 商品基础信息与登记参数。
     *
     * @param productNo 商品号（可空；与 keyword 二选一）
     * @param keyword   名称 / 类目关键词（可空；与 productNo 二选一）
     * @return 给模型看的商品说明（措辞里已带「未登记就说不登记」的纪律）
     * @throws ClientException 商品不存在 / 两个参数都没给
     */
    public String describeProduct(String productNo, String keyword) {
        ProductDO product = resolveProduct(productNo, keyword);
        List<ProductSkuDO> skus = skuQuery.listByProductNo(product.getProductNo());

        StringBuilder sb = new StringBuilder();
        sb.append("商品 ").append(product.getProductNo())
                .append("「").append(blankTo(product.getName(), "未登记名称")).append("」\n");
        sb.append("- 类目：").append(blankTo(product.getCategory(), "未登记")).append('\n');
        sb.append("- 品牌：").append(blankTo(product.getBrand(), "未登记")).append('\n');
        sb.append("- 状态：").append(describeProductStatus(product.getStatus())).append('\n');
        sb.append("- 价格与规格：").append(describeSkuPrices(skus)).append('\n');
        sb.append("- 规格参数：").append(product.getParams() == null || product.getParams().isBlank()
                ? "商品库中未登记规格参数（库里没写的就是没有，不要按同类商品推测）"
                : product.getParams()).append('\n');
        sb.append("- 简介：").append(product.getDescription() == null || product.getDescription().isBlank()
                ? "商品库中未登记简介"
                : product.getDescription()).append('\n');
        sb.append("以上均为商品库中【实际登记】的信息：库中没有登记的参数不会出现在这里，")
                .append("请不要按同类商品推测；库存与到货情况请用 check_stock 查。");
        return sb.toString();
    }

    // ── 推荐 ────────────────────────────────────────────────────────────────

    /**
     * 按需求关键词 / 品类推荐商品。
     *
     * <p><b>⚠️ 这是「字面匹配」，不是个性化推荐</b>：
     * 只看<b>名称与类目</b>里有没有这个词，命中就是命中 ——
     * <b>不代表最合适、最好或最便宜</b>。要回答「哪个更好」，得拿
     * {@code check_stock} / {@code query_promotions} 的事实，不能由这里下结论。</p>
     *
     * @param keyword  需求关键词或品类
     * @param maxCount 最多几条
     * @return 推荐结果说明（空结果也如实说「没匹配到」）
     */
    public String recommendByKeyword(String keyword, int maxCount) {
        List<String> tokens = tokenize(keyword);
        if (tokens.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "需求关键词为空或只有空格，请补充关键词（如「降噪 耳机」「咖啡机」「礼物」）后重试");
        }
        int limit = Math.max(1, Math.min(maxCount, MAX_RECOMMEND));

        // ⚠️ 候选数取 limit 的若干倍：最终是否命中由代码里的字面匹配判定，
        //    SQL 先多取一些，避免「召回到但被代码判掉」之后条数不够。
        List<ProductDO> candidates = productQuery.searchCandidates(tokens, limit * 4);

        List<ProductDO> matched = new ArrayList<>();
        for (ProductDO candidate : candidates) {
            if (candidate != null && matchesAnyToken(candidate, tokens)) {
                matched.add(candidate);
                if (matched.size() >= limit) {
                    break;
                }
            }
        }
        if (matched.isEmpty()) {
            return "商品库中没有名称或类目命中「" + keyword + "」的商品。"
                    + "请建议用户换个说法（用品类词，如「耳机」「咖啡机」「台灯」），"
                    + "或用 query_product 查已知商品号（形如 P1001）。";
        }

        Map<String, List<ProductSkuDO>> skusByProduct = loadSkusOf(matched);
        StringBuilder sb = new StringBuilder();
        sb.append("按名称与类目【字面匹配】到 ").append(matched.size()).append(" 件商品（命中不代表最合适）：\n");
        for (ProductDO product : matched) {
            sb.append("- ").append(product.getProductNo())
                    .append("「").append(blankTo(product.getName(), "未登记名称")).append("」")
                    .append("｜类目：").append(blankTo(product.getCategory(), "未登记"))
                    .append("｜品牌：").append(blankTo(product.getBrand(), "未登记"))
                    .append("｜价格：").append(describePriceRange(skusByProduct.get(product.getProductNo())))
                    .append('\n');
        }
        sb.append("⚠️ 以上是按名称 / 类目做字面匹配的结果，不是个性化推荐：命中不代表最合适、最好或最便宜。")
                .append("要比价、看库存或看优惠，请用 check_stock / query_promotions 拿事实，不要替用户下结论。");
        return sb.toString();
    }

    // ── 库存 ────────────────────────────────────────────────────────────────

    /**
     * 库存与是否有货。
     *
     * <p><b>⚠️ 不给预计到货日期</b>：到货排期在仓库系统里，本服务查不到；
     * 库存 0 就如实说「当前无货」，<b>不推测补货时间</b>。</p>
     *
     * @param productNo 商品号
     * @return 逐规格的库存与合计
     * @throws ClientException 商品不存在
     */
    public String describeStock(String productNo) {
        ProductDO product = findProduct(productNo);
        List<ProductSkuDO> skus = skuQuery.listByProductNo(product.getProductNo());

        StringBuilder sb = new StringBuilder();
        sb.append("商品 ").append(product.getProductNo())
                .append("「").append(blankTo(product.getName(), "未登记名称")).append("」当前库存：\n");
        if (skus == null || skus.isEmpty()) {
            sb.append("- 商品库中未登记该商品的规格与库存，无法判断当前是否有货。\n");
            sb.append("到货时间以仓库实际排期为准，本工具【不提供到货时间预估】。");
            return sb.toString();
        }

        int total = 0;
        for (ProductSkuDO sku : skus) {
            if (sku == null) {
                continue;
            }
            int stock = sku.getStock() == null ? 0 : sku.getStock();
            boolean onSale = ON_SALE.equals(sku.getStatus());
            if (onSale) {
                total += stock;
            }
            sb.append("- ").append(blankTo(sku.getSkuNo(), "未登记 SKU 号"))
                    .append("（").append(blankTo(sku.getSpec(), "规格未登记")).append("）：库存 ")
                    .append(stock);
            if (!onSale) {
                sb.append("（该规格已下架，不计入合计）");
            } else if (stock <= 0) {
                sb.append("（当前无货）");
            } else {
                sb.append("（有货）");
            }
            sb.append('\n');
        }
        sb.append("合计在售库存：").append(total)
                .append(total > 0 ? "（当前有货）" : "（当前无货）").append('\n');
        sb.append("到货时间以仓库实际排期为准，本工具【不提供到货时间预估】，也不承诺发货时效。");
        return sb.toString();
    }

    // ── 优惠 ────────────────────────────────────────────────────────────────

    /**
     * 当前生效的优惠活动与当前用户可用的券。
     *
     * <p><b>⚠️ 券是用户级数据</b>：用户券必须按 {@code userId} 过滤；
     * {@code userId} 为空（身份上下文没建立）时<b>只查公共活动</b>，
     * 并如实说「暂时查不到你名下的券」—— 宁可少说，不可串户。</p>
     *
     * <p><b>⚠️ 不承诺优惠金额</b>：只报券面登记的门槛与优惠值，
     * 是否可用、实际减多少以结算页为准。</p>
     *
     * @param productNo 商品号（可空；不填表示查全部活动）
     * @param userId    当前用户（来自已鉴权身份）
     * @return 优惠说明
     * @throws ClientException 传了商品号但商品不存在
     */
    public String describePromotions(String productNo, String userId) {
        LocalDateTime now = LocalDateTime.now();

        String category = null;
        boolean scoped = productNo != null && !productNo.isBlank();
        if (scoped) {
            ProductDO product = findProduct(productNo);
            category = product.getCategory();
        }

        // 时间窗判定放在代码里：SQL 只按状态过滤，「现在是不是生效中」是业务规则
        List<CouponDO> effective = new ArrayList<>();
        for (CouponDO coupon : couponQuery.listByStatus(COUPON_ACTIVE)) {
            if (coupon != null && withinWindow(coupon, now)) {
                effective.add(coupon);
            }
        }

        StringBuilder sb = new StringBuilder();
        List<CouponDO> applicable = new ArrayList<>();
        for (CouponDO coupon : effective) {
            if (!scoped || scopeMatches(coupon, category)) {
                applicable.add(coupon);
            }
        }
        if (scoped) {
            sb.append("商品 ").append(productNo.trim())
                    .append("（类目：").append(blankTo(category, "未登记")).append("）当前可用的优惠：\n");
        } else {
            sb.append("当前生效的优惠活动：\n");
        }
        if (applicable.isEmpty()) {
            sb.append("- 暂未查到").append(scoped ? "适用于该商品的" : "").append("优惠活动。\n");
        } else {
            int lines = 0;
            for (CouponDO coupon : applicable) {
                if (lines++ >= MAX_COUPON_LINES) {
                    sb.append("- （其余 ").append(applicable.size() - MAX_COUPON_LINES).append(" 条略）\n");
                    break;
                }
                sb.append("- ").append(describeCoupon(coupon)).append('\n');
            }
        }

        sb.append('\n');
        appendUserCoupons(sb, effective, userId, category, scoped);

        sb.append("⚠️ 券是否可用、实际优惠多少【以结算页为准】：本工具只返回券面登记的门槛与优惠值，")
                .append("不承诺优惠金额，也不计算最终到手价。");
        return sb.toString();
    }

    /** 追加「你名下的券」段落（用户级数据，按 userId 过滤）。 */
    private void appendUserCoupons(StringBuilder sb,
                                   List<CouponDO> effective,
                                   String userId,
                                   String category,
                                   boolean scoped) {
        if (userId == null || userId.isBlank()) {
            sb.append("你名下的可用券：未能确认当前用户身份，暂时查不到你名下的优惠券。\n");
            return;
        }
        List<UserCouponDO> mine = new ArrayList<>();
        for (UserCouponDO uc : couponQuery.listUserCoupons(userId, USER_COUPON_UNUSED)) {
            if (uc == null) {
                continue;
            }
            // ★ 数据范围再挡一次：即便查询端口忘了按用户过滤，这里也不把别人的券吐出来
            if (!userId.equals(uc.getUserId())) {
                continue;
            }
            if (!USER_COUPON_UNUSED.equals(uc.getStatus())) {
                continue;
            }
            mine.add(uc);
        }
        if (mine.isEmpty()) {
            sb.append("你名下的可用券：当前没有可用的券。\n");
            return;
        }
        sb.append("你名下的可用券：\n");
        for (UserCouponDO uc : mine) {
            CouponDO coupon = findByCouponNo(effective, uc.getCouponNo());
            if (coupon == null) {
                // 「用户还持有」≠「用户还能用」：券模板已过期或未启用
                sb.append("- 券 ").append(uc.getCouponNo()).append("：当前不可用（券已过期或未启用）\n");
                continue;
            }
            if (scoped && !scopeMatches(coupon, category)) {
                sb.append("- ").append(coupon.getName())
                        .append("：你持有该券，但【不适用于本商品】（适用：")
                        .append(blankTo(coupon.getScope(), "全场")).append("）\n");
                continue;
            }
            sb.append("- ").append(describeCoupon(coupon)).append('\n');
        }
    }

    // ── 内部小工具 ──────────────────────────────────────────────────────────

    /** 按商品号查；查不到就抛「可自纠」的错（告诉模型怎么改参数）。 */
    private ProductDO findProduct(String productNo) {
        String no = productNo == null ? "" : productNo.trim();
        if (no.isEmpty()) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "商品号为空，无法查询。商品号形如 P1001；若用户只知道商品名，"
                            + "可先用 recommend_products 按品类找到商品号");
        }
        return productQuery.findByProductNo(no)
                .orElseThrow(() -> new ClientException(ErrorCode.INVALID_PARAM,
                        "商品不存在：" + no + "（商品号形如 P1001）。"
                                + "可建议用户确认商品号，或先用 recommend_products 按品类找到商品号后重试"));
    }

    /** 商品号与关键词二选一地解析出商品。 */
    private ProductDO resolveProduct(String productNo, String keyword) {
        String no = trimToNull(productNo);
        if (no != null) {
            return findProduct(no);
        }
        String kw = trimToNull(keyword);
        if (kw == null) {
            throw new ClientException(ErrorCode.INVALID_PARAM,
                    "商品号与关键词至少要提供一个：商品号形如 P1001；"
                            + "只知道名称时可用关键词（如「降噪耳机」「咖啡机」）");
        }
        List<String> tokens = tokenize(kw);
        for (ProductDO candidate : productQuery.searchCandidates(tokens, 20)) {
            if (candidate != null && matchesAnyToken(candidate, tokens)) {
                return candidate;
            }
        }
        throw new ClientException(ErrorCode.INVALID_PARAM,
                "没有找到与「" + kw + "」匹配的商品。商品号形如 P1001；"
                        + "可建议用户换个说法（用品类词），或先用 recommend_products 找商品号");
    }

    /**
     * 关键词拆词元。
     *
     * <p><b>为什么按空白拆</b>：「降噪 耳机」这种<b>多词</b>需求，
     * 整句去 LIKE 是匹配不上的（模型得自己抽关键词才行）；
     * 拆成词元后任一命中即算命中，仍是<b>字面匹配</b>，不是语义检索。</p>
     *
     * <p><b>为什么剔掉控制字符</b>：控制字符对「字面匹配」没有意义，
     * 却能让 ILIKE 的 pattern 变形。</p>
     */
    static List<String> tokenize(String keyword) {
        List<String> tokens = new ArrayList<>();
        if (keyword == null) {
            return tokens;
        }
        for (String raw : keyword.trim().split("\\s+")) {
            String token = raw.trim().toLowerCase(Locale.ROOT)
                    .replaceAll("[\\p{Cntrl}]", "");
            if (token.isEmpty()) {
                continue;
            }
            if (token.length() > MAX_TOKEN_LEN) {
                token = token.substring(0, MAX_TOKEN_LEN);
            }
            if (!tokens.contains(token)) {
                tokens.add(token);
            }
            if (tokens.size() >= MAX_TOKENS) {
                break;
            }
        }
        return tokens;
    }

    /** 商品名或类目是否字面命中任一词元（<b>口径落在代码里</b>，不只靠 SQL）。 */
    private static boolean matchesAnyToken(ProductDO product, List<String> tokens) {
        String name = product.getName() == null ? "" : product.getName().toLowerCase(Locale.ROOT);
        String category = product.getCategory() == null ? "" : product.getCategory().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (name.contains(token) || category.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /** LIKE pattern：转义通配符，保证「字面匹配」不被 {@code %} / {@code _} 放大。 */
    private static String likePattern(String token) {
        String escaped = token
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /** 券是否处在生效时间窗内（<b>边界含端点</b>：start 当天可用、end 当天到点失效）。 */
    private static boolean withinWindow(CouponDO coupon, LocalDateTime now) {
        LocalDateTime start = coupon.getStartTime();
        LocalDateTime end = coupon.getEndTime();
        if (start != null && now.isBefore(start)) {
            return false;
        }
        return end == null || !now.isAfter(end);
    }

    /** 券的适用范围：scope 为空 = 全场；否则必须等于商品类目。 */
    private static boolean scopeMatches(CouponDO coupon, String category) {
        String scope = trimToNull(coupon.getScope());
        if (scope == null) {
            return true;
        }
        return category != null && scope.equals(category.trim());
    }

    /** 在生效券里按券号找一张。 */
    private static CouponDO findByCouponNo(List<CouponDO> coupons, String couponNo) {
        if (couponNo == null) {
            return null;
        }
        for (CouponDO coupon : coupons) {
            if (coupon != null && couponNo.equals(coupon.getCouponNo())) {
                return coupon;
            }
        }
        return null;
    }

    /** 券的一行描述（门槛与面额是<b>登记值</b>，不是承诺）。 */
    private static String describeCoupon(CouponDO coupon) {
        StringBuilder sb = new StringBuilder();
        sb.append("「").append(blankTo(coupon.getName(), "未命名券")).append("」");
        BigDecimal threshold = coupon.getThreshold();
        if (threshold != null) {
            sb.append("：满 ").append(threshold).append(" 可用");
        } else {
            sb.append("：无门槛");
        }
        BigDecimal discount = coupon.getDiscount();
        if (discount != null) {
            sb.append("，券面优惠 ").append(discount);
        }
        sb.append("（适用：").append(blankTo(coupon.getScope(), "全场")).append('）');
        if (coupon.getEndTime() != null) {
            sb.append("，有效期至 ").append(coupon.getEndTime().format(TIME));
        }
        return sb.toString();
    }

    /** 商品状态的人话。 */
    private static String describeProductStatus(String status) {
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case ON_SALE -> "在售";
            case "OFF_SALE" -> "已下架";
            default -> "状态未知（" + status + "）";
        };
    }

    /** 价格与规格一行（价格长在规格上）。 */
    private static String describeSkuPrices(List<ProductSkuDO> skus) {
        if (skus == null || skus.isEmpty()) {
            return "商品库中未登记该商品的规格与价格";
        }
        List<String> parts = new ArrayList<>();
        for (ProductSkuDO sku : skus) {
            if (sku == null || !ON_SALE.equals(sku.getStatus())) {
                continue;
            }
            parts.add(blankTo(sku.getPrice() == null ? null : sku.getPrice().toPlainString(), "价格未登记")
                    + "（" + blankTo(sku.getSpec(), "规格未登记") + "）");
        }
        return parts.isEmpty() ? "商品库中未登记该商品的规格与价格" : String.join("、", parts);
    }

    /** 推荐列表里的价格区间（多规格时给区间，单规格给单价）。 */
    private static String describePriceRange(List<ProductSkuDO> skus) {
        if (skus == null || skus.isEmpty()) {
            return "商品库中未登记价格";
        }
        BigDecimal min = null;
        BigDecimal max = null;
        for (ProductSkuDO sku : skus) {
            if (sku == null || !ON_SALE.equals(sku.getStatus()) || sku.getPrice() == null) {
                continue;
            }
            BigDecimal price = sku.getPrice();
            if (min == null || price.compareTo(min) < 0) {
                min = price;
            }
            if (max == null || price.compareTo(max) > 0) {
                max = price;
            }
        }
        if (min == null) {
            return "商品库中未登记价格";
        }
        return min.equals(max) ? min.toPlainString() : min.toPlainString() + " ~ " + max.toPlainString();
    }

    /** 批量取推荐商品的规格（避免 N+1 查询）。 */
    private Map<String, List<ProductSkuDO>> loadSkusOf(List<ProductDO> products) {
        Map<String, List<ProductSkuDO>> result = new LinkedHashMap<>();
        if (products == null || products.isEmpty()) {
            return result;
        }
        List<String> productNos = new ArrayList<>();
        for (ProductDO product : products) {
            if (product != null && product.getProductNo() != null) {
                productNos.add(product.getProductNo());
            }
        }
        if (productNos.isEmpty()) {
            return result;
        }
        for (ProductSkuDO sku : skuQuery.listByProductNos(productNos)) {
            if (sku == null || sku.getProductNo() == null) {
                continue;
            }
            result.computeIfAbsent(sku.getProductNo(), k -> new ArrayList<>()).add(sku);
        }
        return result;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
