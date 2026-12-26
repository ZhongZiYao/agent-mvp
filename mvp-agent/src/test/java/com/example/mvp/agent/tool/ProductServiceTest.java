package com.example.mvp.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.mvp.agent.tool.ProductTools;
import com.example.mvp.agent.tool.ToolGroups;
import com.example.mvp.business.entity.CouponDO;
import com.example.mvp.business.entity.ProductDO;
import com.example.mvp.business.entity.ProductSkuDO;
import com.example.mvp.business.entity.UserCouponDO;
import com.example.mvp.business.product.ProductService;
import com.example.mvp.core.exception.ClientException;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 售前商品域的口径测试 —— <b>不联网、不烧 token、零外部依赖</b>。
 *
 * <p>本类测的是<b>「不编造」的三条纪律</b>，不是 CRUD：
 * 推荐只返回字面命中的商品、库存 0 就说无货、券按用户过滤、
 * 不承诺到货时效与优惠金额。这四条一旦被改坏，模型就会对着用户编造事实 ——
 * 而这类错误<b>演示时看不出来</b>（答复照样通顺），只有断言能挡住。</p>
 *
 * <p>⚠️ 假端口<b>故意不按 userId 过滤</b>（见 {@code FakeCouponQuery#listUserCoupons}）：
 * 只有端口不守规矩，才能证明<b>服务层自己会再挡一次</b> ——
 * 口径必须落在代码里，而不是只靠 SQL 那一行。</p>
 */
class ProductServiceTest {

    private static final String USER = "u-demo";

    // ── 假端口 ──────────────────────────────────────────────────────────────

    /** 假商品端口：候选可以故意混进不该命中的商品。 */
    private static final class FakeProductQuery implements ProductService.ProductQuery {

        private final Map<String, ProductDO> byNo = new LinkedHashMap<>();
        private final List<ProductDO> candidates = new ArrayList<>();
        private List<String> lastTokens;
        private int lastLimit;

        @Override
        public Optional<ProductDO> findByProductNo(String productNo) {
            return Optional.ofNullable(byNo.get(productNo));
        }

        @Override
        public List<ProductDO> searchCandidates(List<String> tokens, int limit) {
            this.lastTokens = tokens;
            this.lastLimit = limit;
            // ⚠️ 故意不做任何过滤 —— 召回是候选，命中判定归服务层
            return List.copyOf(candidates);
        }
    }

    /** 假 SKU 端口。 */
    private static final class FakeSkuQuery implements ProductService.SkuQuery {

        private final Map<String, List<ProductSkuDO>> byProduct = new LinkedHashMap<>();

        @Override
        public List<ProductSkuDO> listByProductNo(String productNo) {
            return byProduct.getOrDefault(productNo, List.of());
        }

        @Override
        public List<ProductSkuDO> listByProductNos(List<String> productNos) {
            List<ProductSkuDO> all = new ArrayList<>();
            for (String productNo : productNos) {
                all.addAll(listByProductNo(productNo));
            }
            return all;
        }
    }

    /** 假优惠端口。 */
    private static final class FakeCouponQuery implements ProductService.CouponQuery {

        private final List<CouponDO> coupons = new ArrayList<>();
        private final List<UserCouponDO> userCoupons = new ArrayList<>();
        private String lastUserId;
        private String lastUserCouponStatus;

        @Override
        public List<CouponDO> listByStatus(String status) {
            List<CouponDO> out = new ArrayList<>();
            for (CouponDO coupon : coupons) {
                if (status.equals(coupon.getStatus())) {
                    out.add(coupon);
                }
            }
            return out;
        }

        @Override
        public List<UserCouponDO> listUserCoupons(String userId, String status) {
            this.lastUserId = userId;
            this.lastUserCouponStatus = status;
            // ⚠️ 故意【不按 userId 过滤】：端口不守规矩时，服务层必须自己挡住
            return List.copyOf(userCoupons);
        }
    }

    // ── 数据构造 ────────────────────────────────────────────────────────────

    private static ProductDO product(String productNo, String name, String category) {
        ProductDO product = new ProductDO();
        product.setProductNo(productNo);
        product.setName(name);
        product.setCategory(category);
        product.setBrand("测试品牌");
        product.setStatus("ON_SALE");
        return product;
    }

    private static ProductSkuDO sku(String skuNo, String spec, String price, int stock) {
        ProductSkuDO row = new ProductSkuDO();
        row.setSkuNo(skuNo);
        row.setSpec(spec);
        row.setPrice(new BigDecimal(price));
        row.setStock(stock);
        row.setStatus("ON_SALE");
        return row;
    }

    private static CouponDO coupon(String couponNo, String name, String threshold, String discount,
                                   String scope, LocalDateTime start, LocalDateTime end, String status) {
        CouponDO row = new CouponDO();
        row.setCouponNo(couponNo);
        row.setName(name);
        row.setThreshold(new BigDecimal(threshold));
        row.setDiscount(new BigDecimal(discount));
        row.setScope(scope);
        row.setStartTime(start);
        row.setEndTime(end);
        row.setStatus(status);
        return row;
    }

    /** 生效中的券（时间窗覆盖当下）。 */
    private static CouponDO activeCoupon(String couponNo, String name, String threshold,
                                         String discount, String scope) {
        return coupon(couponNo, name, threshold, discount, scope,
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(30), "ACTIVE");
    }

    private static UserCouponDO userCoupon(String userId, String couponNo, String status) {
        UserCouponDO row = new UserCouponDO();
        row.setUserId(userId);
        row.setCouponNo(couponNo);
        row.setStatus(status);
        row.setObtainedAt(LocalDateTime.now().minusDays(1));
        return row;
    }

    // ── 用例 ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("售前-01：按关键词推荐 ⇒ 只返回名称/类目字面命中的商品")
    void recommendReturnsOnlyLiteralMatches() {
        FakeProductQuery products = new FakeProductQuery();
        products.candidates.add(product("P1001", "降噪蓝牙耳机 Pro", "耳机"));
        products.candidates.add(product("P2001", "便携咖啡机 Air", "咖啡机"));
        products.candidates.add(product("P3001", "纯棉速干运动T恤", "服饰"));
        ProductService service = new ProductService(products, new FakeSkuQuery(), new FakeCouponQuery());

        String out = service.recommendByKeyword("降噪 耳机", 3);

        assertTrue(out.contains("P1001"), "字面命中的耳机应当出现：" + out);
        assertFalse(out.contains("P2001"), "咖啡机不该被「降噪 耳机」命中：" + out);
        assertFalse(out.contains("P3001"), "T恤不该被「降噪 耳机」命中：" + out);
        // 多词需求要拆词元：整句去 LIKE 是匹配不上的
        assertEquals(List.of("降噪", "耳机"), products.lastTokens);
        assertTrue(out.contains("不是个性化推荐"), "要说明这是字面匹配而不是个性化推荐：" + out);
    }

    @Test
    @DisplayName("售前-02：库存为 0 ⇒ 如实说「当前无货」，且不给预计到货日期")
    void zeroStockIsReportedHonestly() {
        FakeProductQuery products = new FakeProductQuery();
        products.byNo.put("P1001", product("P1001", "降噪蓝牙耳机 Pro", "耳机"));
        FakeSkuQuery skus = new FakeSkuQuery();
        skus.byProduct.put("P1001", List.of(sku("S100101", "黑色 / 32GB", "1299.00", 0)));
        ProductService service = new ProductService(products, skus, new FakeCouponQuery());

        String out = service.describeStock("P1001");

        assertTrue(out.contains("当前无货"), "库存 0 必须说无货：" + out);
        assertTrue(out.contains("库存 0"), "库存数要如实给出：" + out);
        assertTrue(out.contains("以仓库实际排期为准"), "要交代到货时间以仓库为准：" + out);
        assertFalse(out.contains("预计到货"), "不得给预计到货日期：" + out);
        assertFalse(out.contains("补货"), "不得推测补货时间：" + out);
        // 任何「预计 N 天到货 / N 天内发货」式的时效承诺都要挡住
        assertFalse(out.matches("(?s).*预计.{0,8}\\d+.*天.*"), "不得出现时效承诺：" + out);
    }

    @Test
    @DisplayName("售前-03：用户券按 user_id 过滤（别人的券不出现）")
    void couponsAreScopedToCurrentUser() {
        FakeProductQuery products = new FakeProductQuery();
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(activeCoupon("C001", "新人全场满减券", "199.00", "20.00", ""));
        coupons.coupons.add(coupon("C003", "夏季全场券", "99.00", "10.00", "",
                LocalDateTime.now().minusDays(90), LocalDateTime.now().minusDays(1), "ACTIVE"));
        coupons.userCoupons.add(userCoupon(USER, "C001", "UNUSED"));
        coupons.userCoupons.add(userCoupon("u-other", "C003", "UNUSED"));
        ProductService service = new ProductService(products, new FakeSkuQuery(), coupons);

        String out = service.describePromotions(null, USER);

        assertEquals(USER, coupons.lastUserId, "查用户券必须带上已鉴权的用户身份");
        assertEquals("UNUSED", coupons.lastUserCouponStatus);
        assertTrue(out.contains("新人全场满减券"), "本人持有的券应当出现：" + out);
        assertFalse(out.contains("C003"), "别的用户的券不该出现（串户就是越权）：" + out);
    }

    @Test
    @DisplayName("售前-04：不承诺优惠金额，券是否可用以结算页为准")
    void doesNotPromiseDiscountAmount() {
        FakeProductQuery products = new FakeProductQuery();
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(activeCoupon("C001", "新人全场满减券", "199.00", "20.00", ""));
        coupons.userCoupons.add(userCoupon(USER, "C001", "UNUSED"));
        ProductService service = new ProductService(products, new FakeSkuQuery(), coupons);

        String out = service.describePromotions(null, USER);

        assertTrue(out.contains("以结算页为准"), "必须交代以结算页为准：" + out);
        assertTrue(out.contains("不承诺优惠金额"), "必须明说不承诺优惠金额：" + out);
        assertFalse(out.contains("保证"), "不得出现「保证省…」：" + out);
        assertFalse(out.contains("必减"), "不得出现「必减…」：" + out);
        assertFalse(out.contains("一定能省"), "不得出现「一定能省…」：" + out);
    }

    @Test
    @DisplayName("售前-05：库里没登记的参数 ⇒ 如实说未登记，不按同类商品推测")
    void unregisteredParamsAreNotInvented() {
        FakeProductQuery products = new FakeProductQuery();
        ProductDO coffee = product("P2001", "便携咖啡机 Air", "咖啡机");
        coffee.setParams(null);
        coffee.setDescription(null);
        products.byNo.put("P2001", coffee);
        ProductService service = new ProductService(products, new FakeSkuQuery(), new FakeCouponQuery());

        String out = service.describeProduct("P2001", null);

        assertTrue(out.contains("商品库中未登记规格参数"), "没登记就要说没登记：" + out);
        assertTrue(out.contains("不要按同类商品推测"), "要提醒模型别推测：" + out);
        // 别的商品才有的参数绝不能出现在这里
        assertFalse(out.contains("续航"), "不得按同类商品补出「续航」：" + out);
        assertFalse(out.contains("降噪"), "不得按同类商品补出「降噪」：" + out);
    }

    @Test
    @DisplayName("售前-06：登记了的参数要如实报出来")
    void registeredParamsAreReportedVerbatim() {
        FakeProductQuery products = new FakeProductQuery();
        ProductDO headphone = product("P1001", "降噪蓝牙耳机 Pro", "耳机");
        headphone.setParams("主动降噪；单次续航 8 小时；颜色：黑 / 白");
        products.byNo.put("P1001", headphone);
        FakeSkuQuery skus = new FakeSkuQuery();
        skus.byProduct.put("P1001", List.of(sku("S100101", "黑色 / 32GB", "1299.00", 86)));
        ProductService service = new ProductService(products, skus, new FakeCouponQuery());

        String out = service.describeProduct("P1001", null);

        assertTrue(out.contains("主动降噪；单次续航 8 小时；颜色：黑 / 白"), "登记的参数要原样给出：" + out);
        assertTrue(out.contains("1299.00"), "价格要给出：" + out);
    }

    @Test
    @DisplayName("售前-07：商品不存在 ⇒ 如实报错（不编造商品）")
    void unknownProductIsReportedHonestly() {
        ProductService service = new ProductService(new FakeProductQuery(), new FakeSkuQuery(), new FakeCouponQuery());

        ClientException e = assertThrows(ClientException.class,
                () -> service.describeProduct("P9999", null));

        assertTrue(e.getMessage().contains("商品不存在"), "要说清商品不存在：" + e.getMessage());
        assertTrue(e.getMessage().contains("P1001"), "报错要告诉模型商品号长什么样：" + e.getMessage());
    }

    @Test
    @DisplayName("售前-08：过期券与未启用券都不报出来")
    void expiredAndInactiveCouponsAreHidden() {
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(activeCoupon("C001", "新人全场满减券", "199.00", "20.00", ""));
        // 时间窗已过 ⇒ 服务层按时间窗过滤掉
        coupons.coupons.add(coupon("C003", "夏季全场券", "99.00", "10.00", "",
                LocalDateTime.now().minusDays(90), LocalDateTime.now().minusDays(1), "ACTIVE"));
        // 未启用 ⇒ 端口按状态过滤掉
        coupons.coupons.add(coupon("C004", "会员日专享券", "599.00", "60.00", "",
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(30), "INACTIVE"));
        ProductService service = new ProductService(new FakeProductQuery(), new FakeSkuQuery(), coupons);

        String out = service.describePromotions(null, USER);

        assertTrue(out.contains("新人全场满减券"), "生效中的券应当出现：" + out);
        assertFalse(out.contains("夏季全场券"), "已过期的券不该出现：" + out);
        assertFalse(out.contains("会员日专享券"), "未启用的券不该出现：" + out);
    }

    @Test
    @DisplayName("售前-09：绑类目的券只对同类目商品生效")
    void scopedCouponOnlyAppliesToItsCategory() {
        FakeProductQuery products = new FakeProductQuery();
        products.byNo.put("P1001", product("P1001", "降噪蓝牙耳机 Pro", "耳机"));
        products.byNo.put("P2001", product("P2001", "便携咖啡机 Air", "咖啡机"));
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(activeCoupon("C001", "新人全场满减券", "199.00", "20.00", ""));
        coupons.coupons.add(activeCoupon("C002", "耳机品类专享券", "999.00", "100.00", "耳机"));
        ProductService service = new ProductService(products, new FakeSkuQuery(), coupons);

        String headphoneOut = service.describePromotions("P1001", USER);
        String coffeeOut = service.describePromotions("P2001", USER);

        assertTrue(headphoneOut.contains("耳机品类专享券"), "耳机类目应当看到耳机券：" + headphoneOut);
        assertFalse(coffeeOut.contains("耳机品类专享券"), "咖啡机不该看到耳机券：" + coffeeOut);
        assertTrue(coffeeOut.contains("新人全场满减券"), "全场券对任何类目都适用：" + coffeeOut);
    }

    @Test
    @DisplayName("售前-10：持有但已过期的券 ⇒ 说「当前不可用」，不说成可用")
    void heldButExpiredCouponIsNotUsable() {
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(coupon("C003", "夏季全场券", "99.00", "10.00", "",
                LocalDateTime.now().minusDays(90), LocalDateTime.now().minusDays(1), "ACTIVE"));
        coupons.userCoupons.add(userCoupon(USER, "C003", "UNUSED"));
        ProductService service = new ProductService(new FakeProductQuery(), new FakeSkuQuery(), coupons);

        String out = service.describePromotions(null, USER);

        assertTrue(out.contains("当前不可用"), "持有 ≠ 可用，要说清：" + out);
        assertFalse(out.contains("满 99.00 可用"), "过期券不能被报成可用：" + out);
    }

    @Test
    @DisplayName("售前-11：身份未建立时只报公共活动，不猜用户券")
    void withoutIdentityOnlyPublicPromotions() {
        FakeCouponQuery coupons = new FakeCouponQuery();
        coupons.coupons.add(activeCoupon("C001", "新人全场满减券", "199.00", "20.00", ""));
        coupons.userCoupons.add(userCoupon(USER, "C001", "UNUSED"));
        ProductService service = new ProductService(new FakeProductQuery(), new FakeSkuQuery(), coupons);

        String out = service.describePromotions(null, null);

        assertTrue(out.contains("未能确认当前用户身份"), "身份不明要如实说：" + out);
        assertFalse(out.contains("你名下的可用券：\n- "), "身份不明时不列用户券：" + out);
    }

    @Test
    @DisplayName("售前-12：工具在服务未接入时如实降级，不编造商品/库存/优惠")
    void toolsDegradeWhenServiceIsMissing() {
        ProductTools tools = new ProductTools(null);

        List<String> outs = List.of(
                tools.queryProduct("P1001", null),
                tools.recommendProducts("耳机", null),
                tools.checkStock("P1001"),
                tools.queryPromotions("P1001", null));

        for (String out : outs) {
            assertTrue(out.contains("未接入"), "降级文案要说清未接入数据源：" + out);
            assertFalse(out.contains("有货"), "降级时不能编造库存：" + out);
            assertFalse(out.contains("1299"), "降级时不能编造价格：" + out);
            assertFalse(out.contains("满 199"), "降级时不能编造优惠：" + out);
        }
    }

    @Test
    @DisplayName("售前-13：工具参数不合法时给「可自纠」的提示，而不是干巴巴地失败")
    void toolsGiveActionableParameterErrors() {
        // ⚠️ 这里必须给一个【真的】服务：服务缺失时工具先降级返回，
        //    根本走不到参数校验 —— 用 null 服务去测参数提示，测的是降级不是校验。
        ProductTools tools = new ProductTools(
                new ProductService(new FakeProductQuery(), new FakeSkuQuery(), new FakeCouponQuery()));

        String empty = tools.queryProduct("  ", null);
        String blankKeyword = tools.recommendProducts("   ", null);

        assertTrue(empty.contains("商品号与关键词至少要提供一个"), "要告诉模型怎么改：" + empty);
        assertTrue(empty.contains("P1001"), "要给商品号的样子：" + empty);
        assertTrue(blankKeyword.contains("需求关键词"), "要指出是哪个参数不对：" + blankKeyword);
    }

    @Test
    @DisplayName("售前-14：四个工具的名字与描述口径必须与约定一致")
    void toolContractIsStable() throws Exception {
        // ⚠️ 工具名是【对外契约】：改名会让模型按旧名调用（调不到），
        //    所以用反射把它钉死，而不是只靠 code review。
        assertToolContract("queryProduct", new Class<?>[]{String.class, String.class},
                "query_product", "不要按同类商品推测");
        assertToolContract("recommendProducts", new Class<?>[]{String.class, Integer.class},
                "recommend_products", "不是个性化推荐");
        assertToolContract("checkStock", new Class<?>[]{String.class},
                "check_stock", "不提供预计到货日期");
        assertToolContract("queryPromotions", new Class<?>[]{String.class, RuntimeContext.class},
                "query_promotions", "不承诺优惠金额");

        // 可选参数必须真的可选：框架默认 required=true，漏写 required=false 时模型省略参数就会被驳回
        assertParamRequired("queryProduct", new Class<?>[]{String.class, String.class}, 0, false);
        assertParamRequired("queryProduct", new Class<?>[]{String.class, String.class}, 1, false);
        assertParamRequired("recommendProducts", new Class<?>[]{String.class, Integer.class}, 0, true);
        assertParamRequired("recommendProducts", new Class<?>[]{String.class, Integer.class}, 1, false);
        assertParamRequired("checkStock", new Class<?>[]{String.class}, 0, true);
        assertParamRequired("queryPromotions", new Class<?>[]{String.class, RuntimeContext.class}, 0, false);
    }

    @Test
    @DisplayName("售前-15：本域 4 个工具的 schema 成本要看得见（工具面成本落在每一轮对话上）")
    void productToolSurfaceCostIsVisible() throws Exception {
        // ⚠️ 与 ToolSurfaceCostTest 同一口径：schema 的 JSON 长度 / 1.5（中文按 1.5 字/token 估）
        //    这里单独量本域，是因为「目录全量」变多时，最先该被问的是「这个域的描述是不是太长了」。
        Toolkit toolkit = new Toolkit();
        toolkit.createToolGroup(ToolGroups.PRODUCT, "售前导购：商品 / 推荐 / 库存 / 优惠", true);
        toolkit.registration().tool(new ProductTools(null)).group(ToolGroups.PRODUCT).apply();

        List<ToolSchema> schemas = toolkit.getToolSchemas(List.of(ToolGroups.PRODUCT));
        assertEquals(4, schemas.size(), "售前商品域应当正好 4 个工具");

        String json = new ObjectMapper().writeValueAsString(schemas);
        int tokens = (int) Math.round(json.length() / 1.5);
        System.out.printf("[工具面开销] 售前商品域 = %d 个 ≈%d token%n", schemas.size(), tokens);
        assertTrue(tokens <= 1600, "售前商品域 4 个工具的 schema 已达 " + tokens
                + " token：先回答「这些说明模型真的都需要吗」，再谈加词");
    }

    /** 工具名、触发语与「不承诺什么」都写在注解里 —— 用反射钉住，别让后人改漂了。 */
    private static void assertToolContract(String methodName, Class<?>[] paramTypes,
                                           String expectedToolName, String expectedDisclaimer) throws Exception {
        Method method = ProductTools.class.getMethod(methodName, paramTypes);
        Tool tool = method.getAnnotation(Tool.class);
        assertNotNull(tool, "方法必须带 @Tool 注解：" + methodName);
        assertEquals(expectedToolName, tool.name(), "工具名必须完全一致（改名模型就调不到）：" + methodName);
        String description = tool.description();
        assertTrue(description.contains("当"), "描述缺「当…时调用」的触发语（门禁会红）：" + methodName);
        assertFalse(description.contains("预计明天送达"), "描述里不得出现编造的时效承诺：" + methodName);
        assertTrue(description.contains(expectedDisclaimer),
                "描述必须写清「不承诺什么」—— 期望包含「" + expectedDisclaimer + "」：" + description);
    }

    /** 断言某个入参的 {@code required} 标记。 */
    private static void assertParamRequired(String methodName, Class<?>[] paramTypes,
                                            int index, boolean expectedRequired) throws Exception {
        Method method = ProductTools.class.getMethod(methodName, paramTypes);
        ToolParam param = method.getParameters()[index].getAnnotation(ToolParam.class);
        assertNotNull(param, methodName + " 的第 " + index + " 个参数应带 @ToolParam");
        assertEquals(expectedRequired, param.required(),
                methodName + " 第 " + index + " 个参数的 required 标记不对（可选参数漏写 required=false 会被框架驳回）");
    }
}
