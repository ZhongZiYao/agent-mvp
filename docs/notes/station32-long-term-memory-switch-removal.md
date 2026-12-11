# 站 32 阶段十：删掉「用户级记忆开关」—— 长期记忆默认永远开着

> 起因（用户原话）：
> 「前端 web 有开启关闭记忆功能，现在我想删去这个开启和关闭的功能，
> 默认开启个性化/长期记忆，**用户级别的开关删掉**，前端就直接展示已有的长期记忆即可，
> 对应的数据库表也考虑删掉」

---

## 0. 结论

1. ★ **删掉的是「用户级开关」，不是「用户可控」**：
   - ❌ 删掉：`cs_long_term_memory_consent` 表、`GET/PUT /api/memories/consent`、
     写侧/读侧/注入侧的开关判断、前端面板上的「暂停记忆」按钮；
   - ✅ 保留：`GET /api/memories`（看）、`DELETE /api/memories/{id}`（删一条）、
     `DELETE /api/memories`（清空全部）、H5「我的长期记忆」面板。
   ⇒ **用户能控制的是「看与删」，不是「要不要被记」。**

2. ★ **全局部署级开关仍在**：`mvp.long-term-memory.enabled`（默认 `true`）——
   那是运维的**急停开关**（整个功能下线用），不是用户的偏好，两者不要混。

3. ★ **为什么拆**：开关让「用户能不能被记住」多了一层模糊，也让演示多一个变量；
   而**清空 + 逐条删**已经把用户真正想要的能力覆盖了
   （customer_work 的生产口径是「同意默认拒绝 + 撤回」，
   本项目是 demo ⇒ 保留**可见可删**这条底线即可，不复制整套同意流程）。

4. **验收**：后端 **472 条**（-4：三条开关用例 + 一条工具用例）＋ 前端 **56 条**全绿；
   迁移 `V12__drop_long_term_memory_consent.sql` 已在真机库执行，表已不存在。

---

## 1. 改动清单

### 1.1 后端（删）

| 删掉的东西 | 位置 |
|---|---|
| 领域对象 `LongTermMemoryConsent` | `memory/LongTermMemoryConsent.java` |
| DO `LongTermMemoryConsentDO` | `dao/entity/LongTermMemoryConsentDO.java` |
| Mapper `LongTermMemoryConsentMapper` | `dao/mapper/LongTermMemoryConsentMapper.java` |
| 仓储方法 `loadConsent` / `saveConsent` | `memory/LongTermMemoryRepository.java` + 两个实现 |
| 装配参数 `consentMapperProvider` | `config/ChatConfig.java` |
| 接口 `GET/PUT /api/memories/consent` | `controller/MemoryController.java` |
| 学习器的开关判断（关 ⇒ `DISABLED`） | `memory/LongTermMemoryLearner.java` |
| 工具的开关判断（关 ⇒ 如实说「已暂停」） | `agent/tool/RememberMemoryTool.java` |
| 注入中间件的开关判断（关 ⇒ 空快照） | `agent/middleware/UserMemoryMiddleware.java` |

### 1.2 数据库

```sql
-- postgres/migrations/V12__drop_long_term_memory_consent.sql
DROP TABLE IF EXISTS cs_long_term_memory_consent;
```

⚠️ `cs_long_term_memory`（记忆主表）与 `cs_long_term_memory_cursor`（游标表）**不动**。

### 1.3 前端

| 删掉的东西 | 位置 |
|---|---|
| `getMemoryConsent` / `setMemoryConsent` + `MemoryConsent` 类型 | `mvp-web/src/api/memory.ts` |
| 面板上的「暂停记忆（保留数据）」按钮、`consentEnabled` 状态、`toggleConsent()` | `mvp-web/src/views/MemoryView.vue` |

⇒ 面板现在只有：**列表 + 逐条删除 + 清空全部**。

### 1.4 脚本与讲稿

| 位置 | 改动 |
|---|---|
| `scripts/demo_long_term_memory.py` | 环节 ③ 从「关开关」改成「**删掉一条**」（变量仍是「唯一变量」） |
| `scripts/verify_memory_no_loss.py` | 去掉开关前置检查 |
| `docs/notes/long-term-memory-demo-script.md` | 环节 3 改写；故障预案里「开关没生效」改成「删的不是那一条」 |

---

## 2. 保留的「用户可控」能力（一条不删）

| 能力 | 接口 | 说明 |
|---|---|---|
| 看得见 | `GET /api/memories` | 只返回自己的（身份取自 JWT） |
| 删一条 | `DELETE /api/memories/{id}` | 数据库走**失效**（`invalid_at`），内存实现直接移除 |
| 清空全部 | `DELETE /api/memories` | 物理删 + **推进游标**（否则在飞的抽取会把记忆写回来） |
| 对话里说「全删了」 | 裁决器判 `CLEAR` | 自然语言路径 |
| 保留期 | 90 天 + 定时清理 | 个人信息不能无限期留存 |

⇒ **「记忆是从用户自己的话里抽出来的、会长期影响他之后的每一次对话」这件事，
必须让用户看得见、删得掉** —— 这一条没动，动的只是「要不要被记」这个开关。

---

## 3. 对外讲解这一条

> 「长期记忆我做了**用户可见可删**：列表、逐条删、清空全部，外加 90 天保留期。
> 我**没有**做用户级的『同意/撤回开关』——
> 那是 customer_work 生产口径的东西（默认拒绝 + 撤回 + 导出，四件套），
> 我这个是 demo，做整套是过度工程。
> 所以我把它收敛成：**长期记忆默认开着，但用户随时看得见、删得掉、清得掉**。
> 真正的『停止处理』需求，我用**保留期 + 清空**来兜 ——
> 用户不想被记，最直接的动作是『删掉』，而不是『暂停』。」

⇒ 这比「我做了个开关」更能讲清楚**取舍**：知道生产上要什么、知道自己这版为什么不做。

---

## 4. 涉及文件

| 文件 | 动作 |
|---|---|
| `src/main/java/com/example/mvp/memory/LongTermMemoryConsent.java` | 删 |
| `src/main/java/com/example/mvp/dao/entity/LongTermMemoryConsentDO.java` | 删 |
| `src/main/java/com/example/mvp/dao/mapper/LongTermMemoryConsentMapper.java` | 删 |
| `src/main/java/com/example/mvp/memory/LongTermMemoryRepository.java` | 删两个方法 |
| `src/main/java/com/example/mvp/memory/InMemoryLongTermMemoryRepository.java` | 删两个方法 + map |
| `src/main/java/com/example/mvp/memory/MybatisLongTermMemoryRepository.java` | 删两个方法 + 构造参数 |
| `src/main/java/com/example/mvp/config/ChatConfig.java` | 删装配参数 |
| `src/main/java/com/example/mvp/controller/MemoryController.java` | 删两个接口 + 两个 record |
| `src/main/java/com/example/mvp/memory/LongTermMemoryLearner.java` | 删开关判断 |
| `src/main/java/com/example/mvp/agent/tool/RememberMemoryTool.java` | 删开关判断 |
| `src/main/java/com/example/mvp/agent/middleware/UserMemoryMiddleware.java` | 删开关判断 |
| `postgres/migrations/V12__drop_long_term_memory_consent.sql` | 新增（DROP TABLE） |
| `mvp-web/src/api/memory.ts` | 删两个方法 + 类型 |
| `mvp-web/src/views/MemoryView.vue` | 删按钮 + 状态 + 方法 |
| `src/test/java/com/example/mvp/memory/LongTermMemoryComplianceTest.java` | 删三条开关用例 |
| `src/test/java/com/example/mvp/agent/tool/RememberMemoryToolTest.java` | 删一条开关用例 |
| `scripts/demo_long_term_memory.py` | 环节 ③ 改为「删一条」 |
| `scripts/verify_memory_no_loss.py` | 删开关前置检查 |
| `docs/notes/long-term-memory-demo-script.md` | 环节 3 改写 |
| `docs/notes/station32-long-term-memory-compliance.md` | 标注「本节已作废」 |
| `docs/notes/long-term-memory-3way-comparison.md` | 「同意机制」一行改为「已下线」 |
