# RAG 落地需要什么基础设施

> 采集日期：2026-12-07
> 方法：**每条结论都是实测**（javap 反编译 / 真机 API 调用 / 本机环境探测），不是文档转述。
> 用途：回答「站 5 剩余的 RAG 部分，接下来需要什么基础设施」。

---

## 一、结论先行

> **框架侧几乎不需要新东西。** `Knowledge` 只是一个 **2 方法的接口**，
> 向量库框架自带 5 种实现，embedding 有 3 种现成实现。
>
> **真正需要补的只有一处：一个 MiniMax embedding 适配器。**
> 因为 MiniMax 的 embedding API **参数格式与 OpenAI 不兼容**，框架自带的
> `OpenAITextEmbedding` 直连会被拒。

---

## 二、框架已经给了什么（实测）

### 2.1 `Knowledge` 只是一个接口 —— 「废弃」不等于「不能用」

```java
public interface io.agentscope.core.rag.Knowledge {
    Mono<Void> addDocuments(List<Document>);
    Mono<List<Document>> retrieve(String query, RetrieveConfig config);
}
```

`javap -v` 确认它标着 `@Deprecated(forRemoval=true)`，**但它只是个接口** ——
**实现它毫无障碍**，没有任何「框架不许你用」的机制。

> ⚠️ 这修正了「绕开废弃类」的常见误解：
> **真正需要绕开的是「继承/引用废弃的具体实现」，而不是「实现一个被标了废弃的接口」。**
> 框架自己的 `KnowledgeRetrievalTools` / `GenericRAGHook` 也都依赖这个接口 ——
> **用它们就必然引用它**，所以「完全不用 `Knowledge`」这条路是走不通的。

### 2.2 向量库：框架自带 5 种

`agentscope-extensions-rag-simple` 2.0.5 里的 `io.agentscope.core.rag.store`：

| 实现 | 用途 | 本项目是否需要 |
|---|---|---|
| `InMemoryStore` | 内存向量库，`Builder.dimensions(int)` | ✅ **默认选它** |
| `PgVectorStore` | PostgreSQL + pgvector | ⬜ 多实例/持久化时再说 |
| `MilvusStore` | Milvus | ⬜ |
| `QdrantStore` | Qdrant | ⬜ |
| `ElasticsearchStore` | ES | ⬜ |

`VDBStoreBase` 接口只有 3 个方法（`add` / `search` / `delete`）。

> **JD 说「熟悉数据库（MySQL/PostgreSQL/Redis 等）」** ——
> ★ **站 10 已落地**：agent-mvp 现在就是 **PostgreSQL 17 + pgvector** ——
> 业务表与向量表同库，`cs_knowledge_vector` 配 HNSW 索引（`vector_cosine_ops`）。
> 这条不再需要「为了贴 JD 而多挂一个依赖」，而是**已经有一个 PG + 向量检索的落地**
> （实测：`vector(1536)` 写入、`metadata->>'category'` JSONB 查询、`<=>` 余弦召回、
> `EXPLAIN` 确认走 `idx_kv_embedding` 的 HNSW 索引）。
> 框架侧仍可用 `PgVectorStore` 接管检索面，或直接用我们自己的表。
> 如果想在这条上加分，用 `PgVectorStore` 会更贴（PostgreSQL + 向量扩展正好在 JD 列表里）。
> 但**对外讲解前不建议**：多一个外部依赖 = 多一个失败点，而 `InMemoryStore` 已经够证明「RAG 跑通了」。

### 2.3 embedding：框架自带 3 种

| 实现 | 构造 |
|---|---|
| `OpenAITextEmbedding` | `Builder.apiKey / modelName / dimensions / executionConfig / baseUrl` |
| `DashScopeTextEmbedding` | 阿里百炼 |
| `OllamaTextEmbedding` | 本地 Ollama |

`EmbeddingModel` 接口只有 2 个方法：
```java
Mono<double[]> embed(ContentBlock);
String getModelName();
int getDimensions();
```

---

## 三、★ 唯一需要自建的东西：MiniMax embedding 适配器

### 3.1 为什么不能直接用 `OpenAITextEmbedding`

MiniMax 的 embedding API **端点路径与 OpenAI 相同**（`POST /v1/embeddings`），
**但请求体和响应体完全不同**：

| | OpenAI 标准 | MiniMax 实际 |
|---|---|---|
| 请求参数 | `input` | **`texts`（字符串数组）** |
| 额外必填 | 无 | **`type`（`db` 入库 / `query` 检索）** |
| 响应字段 | `data[].embedding` | **`vectors`（二维数组）** |
| 模型名 | `text-embedding-3-small` | `embo-01`（或 `embo1`） |

⇒ 用 OpenAI 格式发过去会被拒（缺 `texts` + `type`）。

### 3.2 实测（本机真实调用，2026-12-07）

```
HTTP 200
top-level keys: ['vectors', 'total_tokens', 'base_resp']
vectors count: 2
dimension: 1536
```

请求体：
```json
{"model": "embo-01", "texts": ["退货政策", "退款到账时间"], "type": "db"}
```

- 端点：`https://api.minimaxi.com/v1/embeddings`（国内站；国际站 `api.minimax.io`）
- 鉴权：`Authorization: Bearer <MINIMAX_API_KEY>`（**与 chat 共用同一个 Key，不额外要 Key**）
- **维度 1536** —— 这个数**官方文档没公开，是本次实测出来的**（`InMemoryStore.builder().dimensions(1536)` 必须用这个值）

> ⚠️ `type` 的语义：**入库用 `db`，检索用 `query`** ——
> MiniMax 对两者用了不同的向量计划，混用会显著降低召回质量。

### 3.3 自建的东西有多小

只需实现 `EmbeddingModel` 的 **2 个方法**：

```java
public class MiniMaxTextEmbedding implements EmbeddingModel {
    @Override public Mono<double[]> embed(ContentBlock block) { /* POST /v1/embeddings，解析 vectors[0] */ }
    @Override public String getModelName() { return "embo-01"; }
    @Override public int getDimensions() { return 1536; }
}
```

**没有新建任何基础设施** —— 这是本项目的第一条纪律：
**框架给了接口，实现接口；框架没给的东西才自己写。**

---

## 四、本机环境清单（当前状态）

| 依赖 | 状态 | 说明 |
|---|---|---|
| JDK 21 | ✅ `/d/Program Files/JAVA/jdk-21` | 项目基线；系统默认是 17，**必须显式切换** |
| Maven 3.9.11 | ✅ | 本地仓库在 `apache-maven-3.9.11/repository`（**不是 `~/.m2`**） |
| Node 24 / npm 11 | ✅ | 前端工具链 |
| Docker 29.3.0 | ✅ | 镜像构建已验证通过 |
| Redis 容器 | ✅ **运行中**（`agent-mvp-redis`，redis:7.4-alpine） | 站 5 已用；RAG 阶段不需要 |
| MiniMax chat Key | ✅ `.env` 里的 `MINIMAX_API_KEY` | 已在用 |
| MiniMax embedding | ✅ **同一个 Key 即可**，实测 200 / 1536 维 | **不需要额外申请** |
| 向量库 | ✅ 框架自带 `InMemoryStore` | **不需要装 Milvus/Qdrant/pgvector** |

> **结论：RAG 阶段不需要新增任何外部基础设施。**
> 零新依赖、零新 Key、零新容器 —— 这正是「先做 RAG」性价比高的原因。

---

## 五、RAG 的最小实现方案（待执行）

```
1. pom.xml 加 agentscope-extensions-rag-simple（版本由 BOM 管）
2. 新增 MiniMaxTextEmbedding（实现 EmbeddingModel，2 个方法）
3. 新增 MvpKnowledge 实现 Knowledge（内部用 InMemoryStore + MiniMaxTextEmbedding）
4. 启动时把知识库 Markdown 切块 → embed → addDocuments
5. Agent 挂 GenericRAGHook（RAGMode.GENERIC，框架自动检索注入）
   —— 或 KnowledgeRetrievalTools（RAGMode.AGENTIC，模型自己调）
6. 测试：确定性假 embedding（不联网）+ 命中/不命中双路径断言
```

### 知识库内容（要真实，不能是占位符）

电商售后政策 Markdown —— 退货时限、运费险、退款到账时间、换货条件。
**必须是「模型不可能自己知道」的业务规则**（比如「退款 3 个工作日到账」），
这样真机验证才证明「检索注入了上下文」，而不是「模型本来就会答」。

---

## 六、测试纪律（沿用本项目一贯做法）

| 要求 | 理由 |
|---|---|
| 单测用**确定性假 embedding**，不联网 | CI 零 secret、零烧 token、零失败点 |
| 命中 / 不命中**双路径**都要有断言 | 只测命中 ⇒ 「没命中时会不会乱编」测不到 |
| 真机验证要证明**答案引用了知识库内容** | 否则分不清「检索生效」与「模型本来就会」 |

---

## 七、对外讲解这一段

**一句话版**：

> RAG 这块我确认了框架的边界：`Knowledge` 虽标了废弃，但它只是个两方法接口，
> **向量库框架自带 5 种实现**（InMemory / PgVector / Milvus / Qdrant / ES）。
> 我实测发现 MiniMax 的 embedding API 参数格式和 OpenAI 不兼容（要用 `texts` + `type`，
> 响应是 `vectors`），所以框架自带的 OpenAI embedding 直连会被拒 ——
> **我只需要实现 `EmbeddingModel` 的两个方法**，零新增依赖、零新增 Key。

**追问点**：

1. 「为什么不用现成的 embedding 客户端？」
   → 「MiniMax 的请求体是 `texts` + `type`（入库 db / 检索 query 用不同向量计划），
   响应是 `vectors` 而不是 `data[].embedding`。**端点路径相同但协议不兼容**，
   现成的 OpenAI 客户端会被拒。而 `EmbeddingModel` 只有两个方法，实现成本极低。」

2. 「向量维度是多少？」
   → 「**1536，实测出来的** —— MiniMax 官方文档没公开这个数，
   而 `InMemoryStore.builder().dimensions(...)` 必须传对，否则检索结果全是错的。」

3. 「怎么保证检索真的生效？」
   → 「知识库放的是模型不可能自己知道的业务规则（比如『退款 3 个工作日到账』）。
   真机验证要看到**答案引用了知识库内容** —— 否则分不清是检索生效还是模型本来就会答。
   单测则用确定性假 embedding，覆盖命中与不命中双路径。」
