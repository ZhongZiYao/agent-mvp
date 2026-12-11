# 站 32 阶段八：去掉分类与召回，回归「全量注入」+ 修重复写入

> 起因（用户原话）：
> 「我觉得默认值可以改大点，改成 10w。还有这里的长期记忆的实现我觉得不需要那么复杂，
> 因为长期记忆其实量也不大…我只想做全量注入吧…需要做后续再扩展，
> 所以我想你将这个记忆分类、分成身份、约束、偏好的功能代码可以去掉，不需要做分类，
> 对齐 ragent 的裁决器即可」
> 外加：「『不接受电话催收』+『我不接受电话催收』我觉得是写了两遍的问题，
> 一遍是用户提出后端立刻调工具写、以及模型裁决自动写，导致重复写入了」

---

## 0. 结论

1. ★ **分类功能整体下线**（对齐 ragent）：`category` 字段、`Category` 枚举、规则分类器、
   裁决器的分类段、解析时的分类兜底、表列（V11 迁移 DROP）、前端标签 —— **全部删掉**。
2. ★ **召回功能整体下线**：`LongTermMemoryRecall` 类、三个召回配置项、召回判定 —— 全删。
   注入回到 ragent 的口径：**该用户的全部有效记忆，每轮全量注入**。
3. ★ **重复写入的根因确认是「两条路都写」**（用户的判断正确）：
   `remember_memory` 工具（当轮写）+ 后台裁决（对话后写）⇒ 同一条事实被写两遍。
4. ★ **修法：服务端归一化判重** —— 判重从「内容字符串完全相同」改成「归一化后相同」
   ⇒ **两条路都走这个编辑计划** ⇒ 判重对两路同时生效。
5. ⚠️ **实测仍有残留**：同义改写（「仅接受电子发票」vs「只接受电子发票」）挡不住
   ⇒ 字面判重只能挡「加了主语/前缀」那一类。详见 §4。
6. **后端 462 条 + 前端 56 条测试全绿**，前端构建通过。

---

## 1. 删了什么（对齐 ragent）

| 删掉 | 位置 |
|---|---|
| `category` 字段 + `Category` 枚举 + 规则分类器 | `memory/LongTermMemoryItem` |
| `category` 字段 | `memory/LongTermMemoryDecision`、`LongTermMemoryEdit.Addition/Update` |
| 分类提示词段 + 解析时的分类兜底 | `memory/LongTermMemoryJudge` |
| **整个召回器** | `memory/LongTermMemoryRecall`（+ 其测试） |
| 三个召回配置项 | `config/LongTermMemoryProperties` |
| 召回逻辑 | `agent/middleware/UserMemoryMiddleware` ⇒ 改回全量注入 |
| 表列 `category` | `postgres/migrations/V11__drop_long_term_memory_category.sql` |
| 前端分类标签 | `mvp-web/src/api/memory.ts`、`views/MemoryView.vue` |

### 1.1 现在的注入（= ragent 口径）

```java
List<LongTermMemoryItem> active = repository.listActiveItems(userId);
log.info("[memory] 记忆注入：有效 {} 条，问题「{}」⇒ 全量注入 {} 条：{}", ...);
return new LongTermMemoryItem.Snapshot(active);
```

⚠️ **为什么全量是对的**（阶段七的调研结论）：
Mem0 的「召回省 51~72% token」是在 **500 条**量级上测的；
长期记忆的量本来就不大 ⇒ 全量成本可忽略，且**不会漏**（相关召回是会漏的）。

⇒ 未来记忆攒到几十上百条、噪声开始挤占上下文时，再按 Zep 的
「Search → Rerank → Construct」引入召回 —— **那时是扩展，不是现在**。

---

## 2. 重复写入：根因与修法

### 2.1 根因（实测复现）

```
用户：记住，我不接受电话催收，只接受短信通知。
        │
        ├─【路 1】模型看到「记住」⇒ 调 remember_memory 工具 ⇒ 当场写入
        │          「我不接受电话催收」
        └─【路 2】对话结束 ⇒ 后台裁决器读【本批发言】⇒ 又抽出一条
                   「不接受电话催收」
        ⇒ 同一件事，两条记忆
```

⚠️ **ragent 也是两条路并存**（`flush_memory` 工具 + 后台抽取），
它靠「判的范围不同」降低重叠（工具只判**这一条**消息、后台判一批），
但**没有根除**：它的判重是 `content + sourceMessageId + expressedAt` **三者全等**
⇒ 措辞一变就判不出重复。

### 2.2 修法：服务端归一化判重

```java
/**
 * 归一化：去标点/空白 + 去掉开头的主语与「记住」类动词。
 * 「我不接受电话催收」⇒「不接受电话催收」
 * 「记住，我只要电子发票」⇒「我只要电子发票」
 */
private static String normalize(String content) { ... }
```

⚠️ **刻意不去掉否定词** ——「接受电话催收」与「不接受电话催收」是**两件相反的事**，
去掉否定词会把它们判成同一条 ⇒ 那才是真错误。

★ **为什么放在 `Edit.plan` 而不是别处**：**两条路都走这个编辑计划**
⇒ 判重放在这里就同时挡住「工具写」与「裁决写」，不需要在两处各写一遍。

★ 提示词也补了一条「同一件事只记一条：不要换个说法再记一遍」（提示词是软约束，服务端判重是硬约束）。

---

## 3. ★ 真机实测（本地 qwen3:8b，3 句带「记住」的话）

```
① 记忆 5 条：
     · 仅通过短信接收通知
     · 收货地址在杭州
     · 仅接受电子发票
     · 只接受电子发票      ← ⚠️ 同一件事的两路写法
     · 不接受电话催收

② 问「我开发票抬头用什么？不接受电话催收对吧？」
   A: 您不接受电话催收，这点已记录。关于发票抬头，您需要提供具体的公司名称或个人姓名，
      我们仅支持电子发票的开具。请补充抬头信息以便为您处理。
```

⚠️ **「仅接受电子发票」与「只接受电子发票」仍是两条** ⇒
**归一化判重挡不住同义改写**（它只挡「加了主语/前缀」那一类）。

⇒ **语义级去重做不到**（业界也一样：Mem0 靠向量检索 + LLM 判断、Zep 靠图谱）。
⇒ 彻底解法有两条：
1. **让两条路不都写**（比如工具写入时把该条消息标记为「已处理」，后台抽取时跳过它）
   —— 需要框架给出「本轮请求消息 id」（ragent 用的就是 `AgentTraceContextKeys.REPLY_TO_MESSAGE_ID`）；
2. **让裁决器在提示词里逐条对照已有记忆**，同义时用 `UPDATE` 而不是 `ADD`
   —— 依赖模型能力（本地 qwen3:8b 没做到）。

---

## 4. 已知边界

1. ⚠️ **同义改写仍会写两遍**（见 §3）⇒ 需要 §2.2 的解法 1 或 2。
2. ⚠️ **删掉的记忆仍可能被重新抽出**（判重集合只含「有效记忆」）
   —— 阶段八未动这一条（它属于「删除语义」问题，不是「分类/召回」问题）。
3. ⚠️ **裁决器仍会用同一个主模型**（阶段五已记）⇒ 本地单并发模型下会互相拖慢（实测未测出）。

---

## 5. 涉及文件

| 类别 | 文件 |
|---|---|
| 删 | `memory/LongTermMemoryRecall`、`test/.../LongTermMemoryRecallTest`、`test/.../LongTermMemoryCategoryTest` |
| 改 | `memory/LongTermMemoryItem`、`LongTermMemoryDecision`、`LongTermMemoryEdit`、`LongTermMemoryJudge`、`LongTermMemoryProperties`、`agent/middleware/UserMemoryMiddleware`、`agent/tool/RememberMemoryTool`、`controller/MemoryController`、`dao/entity/LongTermMemoryDO`、`dao/mapper/LongTermMemoryMapper`、`mvp-web/src/api/memory.ts`、`mvp-web/src/views/MemoryView.vue`、`application.yml` |
| 新增 | `postgres/migrations/V11__drop_long_term_memory_category.sql` |

**测试**：后端 **462 条全绿**（较上一版 490 减少：删掉召回 14 条 + 分类 6 条 + 3 条分类用例 + 召回用例）；
前端 56 条全绿、构建通过。

★ 顺带：这次改造里「提示词里的 JSON 示例被写坏」被 `LongTermMemoryPromptTest` 抓到
⇒ **再次证明「把示例当数据来校验」这条测试是必要的**（它抓到的是我自己的手误）。
