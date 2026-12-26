package com.example.mvp.agent.tool;

import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.product.ProductService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 售前商品域的四个工具（商品详情 / 推荐 / 库存 / 优惠），对齐生产级客服系统的 {@code ProductTools}。
 *
 * <h3>★ 本组全是只读</h3>
 * <p>售前导购<b>不该产生副作用</b>：查商品不建单、不占库存、不发券。
 * 与退款域那组「只登记不执行」的写工具不同，这里连登记都没有。</p>
 *
 * <h3>★ 三条不承诺写进描述里</h3>
 * <ol>
 *   <li><b>不给预计到货日期</b>：到货排期在仓库系统里，查不到就不说；</li>
 *   <li><b>不承诺优惠金额</b>：券面额只是登记值，是否可用以结算页为准；</li>
 *   <li><b>推荐不是个性化推荐</b>：字面命中 ≠ 最合适，
 *       用户问「最便宜/最好」时应改用 {@code check_stock} / {@code query_promotions} 拿事实。</li>
 * </ol>
 *
 * <h3>★ 身份只在优惠工具里用</h3>
 * <p>商品与库存是<b>公共数据</b>，工具签名里<b>不注入</b> {@code RuntimeContext}
 * —— 没有身份参数，模型也就无从「替用户选身份」。
 * 只有 {@code query_promotions} 需要它：<b>用户持有的券是用户级数据</b>，
 * 必须按 {@code RuntimeContext#getUserId()} 过滤。</p>
 */
public class ProductTools {

    /** 推荐条数默认值。 */
    private static final int DEFAULT_MAX_COUNT = 3;

    /** 推荐条数上限（模型要更多时夹到这里）。 */
    private static final int MAX_MAX_COUNT = 5;

    private final ProductService productService;

    public ProductTools(ProductService productService) {
        this.productService = productService;
    }

    /**
     * 查商品基础信息与登记参数。
     *
     * @param productNo 商品号（可空；与 keyword 二选一）
     * @param keyword   名称 / 类目关键词（可空；与 productNo 二选一）
     * @return 商品说明
     */
    @Tool(
            name = "query_product",
            description = "查询商品的基础信息与登记参数（规格、颜色、容量、质保等）。"
                    + "当用户问「这个商品有什么参数」「P1001 是什么」「有没有别的颜色」时调用；"
                    + "商品号形如 P1001，也可用 keyword 按名称或类目找商品（keyword 如「降噪耳机」「咖啡机」），"
                    + "商品号与关键词二选一即可。"
                    + "⚠️ 只返回商品库里【实际登记】的信息：库里没登记的参数不会出现在结果里，"
                    + "此时应如实说「该商品没有登记这项信息」，【不要按同类商品推测】。"
                    + "本工具不承诺优惠金额，也不提供预计发货或到货时间。")
    public String queryProduct(
            @ToolParam(name = "productNo", description = "商品号，形如 P1001；与 keyword 二选一", required = false)
            String productNo,
            @ToolParam(name = "keyword", description = "商品名称或类目关键词，如「降噪耳机」「咖啡机」；与 productNo 二选一",
                    required = false)
            String keyword) {

        if (productService == null) {
            return "当前未接入商品数据源，无法查询商品信息。请提示用户稍后再试，或转人工处理。";
        }
        String no = trimToNull(productNo);
        String kw = trimToNull(keyword);
        if (no == null && kw == null) {
            return "参数不合法：商品号与关键词至少要提供一个。商品号形如 P1001；"
                    + "若用户不知道商品号，可先用 recommend_products 按品类找到商品号。";
        }
        try {
            // ⚠️ 长度用 requireText 兜住（超长截断而不是让 SQL 拿着几百个字符去查）
            String safeNo = no == null ? null : ToolParamValidator.requireText(no, "商品号", 32);
            String safeKw = kw == null ? null : ToolParamValidator.requireText(kw, "商品关键词", 40);
            return productService.describeProduct(safeNo, safeKw);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * 按需求关键词 / 品类推荐商品。
     *
     * @param keyword  需求关键词或品类
     * @param maxCount 最多几条（可空）
     * @return 推荐结果
     */
    @Tool(
            name = "recommend_products",
            description = "按用户的需求关键词或品类推荐商品（售前导购）。"
                    + "当用户说「有没有推荐」「想买…」「送人送什么」「有什么耳机吗」这类需求时调用。"
                    + "keyword 填需求关键词或品类（如「降噪 耳机」「咖啡机」「礼物」）；"
                    + "maxCount 可选，默认 3，最多 5。"
                    + "⚠️ 这是按商品【名称与类目做字面匹配】的结果，【不是个性化推荐算法】："
                    + "命中不代表最合适、最好或最便宜。"
                    + "用户若问「最便宜/最好/哪个性价比高」，应改用 check_stock 与 query_promotions 拿事实，不要替他下结论。")
    public String recommendProducts(
            @ToolParam(name = "keyword", description = "需求关键词或品类，如「降噪 耳机」「咖啡机」「礼物」")
            String keyword,
            @ToolParam(name = "maxCount", description = "最多推荐几条，可空；默认 3，最多 5", required = false)
            Integer maxCount) {

        if (productService == null) {
            return "当前未接入商品数据源，无法推荐商品。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeKeyword = ToolParamValidator.requireText(keyword, "需求关键词", 40);
            int safeMax = ToolParamValidator.clampLimit(maxCount, DEFAULT_MAX_COUNT, 1, MAX_MAX_COUNT);
            return productService.recommendByKeyword(safeKeyword, safeMax);
        } catch (AbstractException e) {
            return "推荐失败：" + e.getMessage();
        }
    }

    /**
     * 查库存与是否有货。
     *
     * @param productNo 商品号
     * @return 库存说明
     */
    @Tool(
            name = "check_stock",
            description = "查询商品当前库存与是否有货。"
                    + "当用户问「有货吗」「还有货吗」「这个颜色还有没有」「能买到吗」时调用，必须先有商品号。"
                    + "商品号形如 P1001；没有商品号时先用 recommend_products 找到商品号再调用。"
                    + "返回每个规格（SKU）的库存数与合计库存。"
                    + "⚠️ 库存为 0 时如实说「当前无货」，不要推测补货时间："
                    + "【到货时间以仓库实际排期为准，本工具不提供预计到货日期，也不承诺发货时效】。")
    public String checkStock(
            @ToolParam(name = "productNo", description = "商品号，形如 P1001")
            String productNo) {

        if (productService == null) {
            return "当前未接入商品数据源，无法查询库存。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeProductNo = ToolParamValidator.requireText(productNo, "商品号", 32);
            return productService.describeStock(safeProductNo);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * 查当前生效的优惠活动与当前用户可用的券。
     *
     * @param productNo 商品号（可空；不填表示查全部活动）
     * @param context   运行时上下文（框架注入；用于取当前用户身份）
     * @return 优惠说明
     */
    @Tool(
            name = "query_promotions",
            description = "查询当前生效的优惠活动与当前用户可用的优惠券。"
                    + "当用户问「有什么优惠」「能用券吗」「满多少减多少」「活动价是多少」时调用。"
                    + "productNo 可选，形如 P1001；不填表示查全部活动。"
                    + "返回活动 / 券的名称、门槛与券面优惠值，以及当前用户名下还没用的券。"
                    + "⚠️ 是否可用与实际优惠【以结算页为准】：本工具【不承诺优惠金额】，也不计算最终到手价，"
                    + "不要替用户认定某张券一定能用上、一定能省下多少。")
    public String queryPromotions(
            @ToolParam(name = "productNo", description = "商品号，形如 P1001；可空，不填表示查全部活动", required = false)
            String productNo,
            RuntimeContext context) {

        if (productService == null) {
            return "当前未接入优惠数据源，无法查询优惠活动。请提示用户稍后再试，或转人工处理。";
        }
        // ⚠️ 用户券是用户级数据 —— 身份从已鉴权上下文取，不从模型给的参数取
        String userId = context == null ? null : context.getUserId();
        try {
            String safeProductNo = trimToNull(productNo);
            if (safeProductNo != null) {
                safeProductNo = ToolParamValidator.requireText(safeProductNo, "商品号", 32);
            }
            return productService.describePromotions(safeProductNo, userId);
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
