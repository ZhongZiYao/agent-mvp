# 站 50：确定性任务轨 + 工具面按需激活（业务域对齐 customer_work）

> 日期：2026-12-15 ｜ 分支：main ｜ 性质：能力补齐（客服 Agent 从「只能查」到「能办」）

## 〇、这一站要解决什么

站 12~49 把 agent-mvp 做成了一个「工程底座型」的客服 Agent：装配、治理链、长期记忆、
上下文预算、RAG 全链路、可复算的评测体系都齐了。但工具面只有 6 个，**全是只读查询**。

对标三个同源项目：

| | 工具数 | 读写拆分 | 业务表 | 意图识别 | 多轮任务态 | 编排级确定性 |
|---|---|---|---|---|---|---|
| agent-mvp（站 49 前） | 6 | 5 读 + 1 记忆写 | 2 | ❌ | ❌ | ❌ |
| ragent | 13 MCP | 7 读 / 6 写 | 10 | ✅ 意图树（KB/MCP/SYSTEM 三类节点） | ❌ | ❌ |
| customer_work | 24 | 15 读 / 9 动作 | 订单/退款/会员/发票/投诉 | ✅ Jev 意图 + 工具面收窄 | ✅ SlotFilling + DialogStage | ⚠️ 阶段由模型行为推动 |
| 参考简历那份 | 15+ 业务 API | 含高风险写动作 | — | ✅ 三轨路由 | ✅ 挂起栈 | ✅ 30+ 节点状态机 |

**结论**：短板不在「场景少」（知识侧已有 8 类政策 51 条 + 黄金集 108 条），而在
「**只能查、不能办**」+「**多轮任务态缺失**」+「**控制流全在模型手里**」。

## 一、三条设计决策（先定纪律，再写代码）

### 决策 1：写操作一律「只登记，不执行」
退款/退货/换货/发票/投诉/改址/取消订单/催发货 —— 全部只写一行「申请单 / 工单」，
状态停在待复核，approver 为空，**不调用任何支付 / 物流 / 开票渠道**。

理由有三条：
1. **口径干净**：customer_work 的原话「受理申请不代表退款获批或资金到账」——照抄这个语义，
   面试时不必解释「我这个 demo 会不会真扣钱」；
2. **无资损风险**：demo 里真退款一旦出错就是真事故；
3. **表模型现成**：`cs_refund` 早就带 `status / approver / approve_time`，
   那张表本来就是「申请单 + 人工复核位」的模型 —— 复用而非新建。

### 决策 2：闸门写在代码里，不写在提示词里
`submit_refund_request` 内部<b>再查一次</b>资格（`RefundEligibilityService`），
资格不过 ⇒ 抛异常 ⇒ 工具返回「未登记：…」。

模型跳步调用会被拒，而不是静默成功。描述里写顺序是给模型看的，代码才是约束。

### 决策 3：工具目录全量，暴露按需
工具从 6 个涨到 20+ 个后，每轮全量暴露会把工具 schema 顶掉大半个上下文预算。
解法不是「少做工具」，而是：

- 所有工具注册进**业务组**（`ToolGroups` + `Toolkit.createToolGroup` + `registration().tool(x).group(g)`）；
- `ToolScopeMiddleware` 在推理期按本轮内容把 `ReasoningInput.tools()` **收窄**到相关组
  （customer_work 的 `JevToolScopeMiddleware` 同构：它也是过滤 `input.tools()`，而不是改 Toolkit 的激活组）；
- 路由先用**规则**（关键词），不引入模型调用：规则零依赖、零延迟、可单测；
  阈值定错的分类器会把「该给工具时不给」，而规则不会。

## 二、这一站落地了什么

### 2.0 成果数字（实测，可复算）
| 口径 | 工具数 | schema token | 占 max-token(8000) |
|---|---|---|---|
| **目录全量**（能力边界） | 25 | ≈7773 | 97% |
| **单轮有效**（每轮真实开销） | 12 | ≈3712 | **46%** |
| 对照：customer_work 全量 24 工具 | 24 | ≈4346 | 54% |

**目录 97% 说明「按需暴露」不是优化，是前提** —— 全量塞进去会直接吃满预算；
所以真正被门禁卡住的是**单轮有效那一列**（上限 55%，超了就得收窄默认组或压短描述）。
测试：`ToolSurfaceCostTest`（4 条，含两个口径 + 单轮 token 上限门禁）。


### 2.1 退款域闭环（批次 1）
| 工具 | 类型 | 说明 |
|---|---|---|
| `check_refund_eligibility` | 只读 | 五条机械规则：订单归属、订单状态、七天时效、重复申请、金额上限 |
| `submit_refund_request` | 写 | 登记待人工复核的申请（不执行支付），内部强制过资格闸 |
| `collect_refund_info` | 动作 | 槽位收集：订单号（正则抽取）+ 退款原因（自由文本追问），进度落库 |
| `transfer_to_human` | 动作 | 转人工工单（安全网） |

配套：两张新表 `cs_handoff` / `cs_slot_filling_progress`（迁移 V13），
`cs_order` 增列 `receiver_address`。

### 2.2 工具面按需激活（机制层）
- `ToolGroups`：BASE / ORDER / REFUND / AFTER_SALE / COMPLAINT / MEMBER / PRODUCT 七组；
- `ToolCatalog`：工厂与测试**共用**同一份注册代码（测试自己拼一份就会与工厂漂移）；
- `ToolScopeMiddleware`（order 117）：规则路由 → 推理期收窄；
- 口径改动：`ToolSurfaceCostTest` 从「钉死 5 个工具」改成**两个口径**：
  **目录全量**（模型在能力上能做什么）与**单轮有效**（默认激活组真正发出去的那部分）。

## 三、怎么验证（可复算）

```bash
cd "/e/Program Files/java_web/agent-mvp"
export JAVA_HOME="D:/Program Files/JAVA/jdk-21"
export PATH="$JAVA_HOME/bin:/d/Program Files/JAVA/apache-maven-3.9.11/bin:$PATH"
mvn -B -o test -Djacoco.skip=true
```

- `RefundEligibilityServiceTest`：五条资格规则逐条钉住；
- `RefundRequestServiceTest`：闸门在代码里（跳步被拒、越权被拒、登记只落一行）；
- `SlotFillingServiceTest`：跨轮收集、正则抽取、自由文本整句取值；
- `ToolScopeMiddlewareTest`：规则路由 + 收窄只留保留组；
- `ToolSurfaceCostTest`：两个口径的工具数与 token 占比（打印在测试输出里）。

## 四、这一站沉淀的纪律

1. **写工具的 description 必须写「不承诺什么」** —— 模型会把描述当承诺。
2. **申请单 ≠ 受理 ≠ 获批 ≠ 到账**，四层语义要在描述里分开。
3. **闸门在代码里**；描述里的顺序是给模型看的，不是约束。
4. **工具面成本要两个口径**：目录全量（能力边界）与单轮有效（真实开销）。
5. **收窄只影响暴露，不影响能力** —— 真正的禁止写在工具内部。

## 四·五、三批并行交付的其余业务域（站 50 批次 2~4）

| 批次 | 工具 | 表 | 测试 |
|---|---|---|---|
| 售后 + 投诉 | `submit_return_request` / `submit_exchange_request` / `check_price_protection` / `request_invoice` / `file_complaint` / `query_complaint` | `cs_after_sale_request` / `cs_invoice_request` / `cs_complaint`（V14/V15） | 17 条 |
| 会员账号 + 订单动作 | `query_points` / `query_member_level` / `resolve_account_issue` / `modify_address` / `cancel_order` / `urge_shipment` | `cs_member` / `cs_urge_request`（V16） | 18 条 |
| 售前商品 | `query_product` / `recommend_products` / `check_stock` / `query_promotions` | `cs_product` / `cs_product_sku` / `cs_coupon` / `cs_user_coupon`（V17） | 15 条 |

加上批次 1 的 21 条，全站新增 **71** 条测试；后端全量 **514 → 585 条，0 失败 0 错误**。

集成期补的两处（站 50 自己的决定）：
- `CANCELLED` 进了订单状态枚举（取消订单会写它；此前 `describeStatus` 会显示「状态未知」）；
- V18 给演示账号 `u-demo` 补了一行 `cs_user`（否则账户类工具只能演示「查无此用户」那条路；
  里面的 password_hash 是**占位串**，不对应任何可登录账号）。

## 五、与参考简历那份的差距（诚实版）

参考简历那份是「任务型客服」：真接了 15+ 业务 API、30+ 节点状态机、20+ 槽位。
agent-mvp 这一站补齐的是**同构能力**（业务闭环 + 多轮任务态 + 工具面治理），
但**规模更小、深度不同**：

- 它的节点状态机是**业务方自己画的流程图**；我们的是「ReAct 轨道 + 确定性业务轨道」双轨。
- 它的挂起栈落在 MongoDB；我们落在 PostgreSQL（与会话状态同一套持久化口径）。
- 它的意图分类是 LangGraph 图里的路由；我们这一站先用规则路由，接口预留（换成分类器不用改结构）。

**没做的**：多 Agent 编排（用户已定先不做）、小模型微调（无 GPU 条件）、
商品域的个性化推荐（只做字面匹配，工具描述里明确说了这不是推荐算法）。
