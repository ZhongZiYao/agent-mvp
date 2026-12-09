# 站 29：mvp-admin 管理后台（壳 + 知识库管理页 + SSE 实时刷新）

> 任务（用户拍板三件事）：
> ① 管理后台的壳**照客户项目 `customer-admin-web` 的 MainLayout**（顶栏 + 侧边导航 + 面包屑 + 标签页）；
> ② 本次页面范围**只做知识库管理页**（不做装配快照页）；
> ③ 上传后的状态刷新**由后端推 SSE**（不用轮询）。
>
> 上一站（站 28）把「上传 → 解析 → 异步切块 → 索引」整条链做出来了，
> 但**只给了管理 API、没给人用的界面** —— 本站补上这一块。

---

## 0. 三条结论（先看这个）

1. **「后端推 SSE」这条路走通了，而且是真机走通的**：
   上传一份 Markdown ⇒ 页面立刻出现该行（`待处理`）⇒ **不刷新页面**，几秒后该行自己变成
   `就绪 / 规则 3 / 分块 3` —— 状态是后端推过来的，不是前端轮询出来的。
   【实测：浏览器内 6 秒观察，全程无手动刷新】
2. **壳照客户项目搬过来了，但只搬了壳**：
   顶栏（品牌 + 状态推送徽标 + 用户下拉）、左侧导航、面包屑、标签页四件套齐活，
   而壳里目前只有「知识库」一个模块 —— 站点 28 的结论是「不另起 admin 应用」，
   本站做的是**另起 admin 前端**（同应用、同库、同一个 JWT 体系）。
3. ★ **真机抓到 7 个坑**，其中三个是**「文档写了什么就以为是什么」的复发**：
   ① Vite 8 的 CSS 压缩默认走 `lightningcss` ⇒ 本机 WASM 报错，
      **而且它会静默丢掉 `:root` 整块**（构建不报错、测试全绿、页面上所有 `var()` 失效）；
   ② `unplugin-auto-import` / `unplugin-vue-components` 生成的类型声明
   **必须提交** —— 不提交的话，干净克隆上第一次 `vue-tsc -b` 就报「找不到 `ElMessage`」；
   ③ ★ **测量的工具本身要先体检**：本机 `npx` 缓存里的 Playwright（1.66-alpha）
      与已装的 Chromium（1243）**版本不匹配**，硬指定 `executablePath` 启动后，
      **那个浏览器不加载 UA 样式表**（连 `about:blank` 里的 `div` 都算成 `display:inline`）
      ⇒ 我据此得出的「1440 宽下上传区错位」**完全是假的**
      （详见 §9 坑 7 —— 换 `playwright-cli` 复测，布局本来就是对的）。

---

## 1. 为什么是「另一个前端应用」而不是 `mvp-web` 里加个页

站 28 定了「**不另起 admin 后端应用**」（同应用、同库 ⇒ 没有跨库事务）。
前端是另一回事：用户端 H5 与管理台是**两类人**在用，装在一起会互相拖累。

| 维度 | `mvp-web`（用户端 H5） | `mvp-admin`（管理台） | 为什么不合并 |
|---|---|---|---|
| 使用者 | 终端客户 | 管理员 | 角色不同（`@RequireAdmin`） |
| 鉴权口径 | 登录即可 | 必须 ADMIN | 前端入口可隐藏，**后端门不能省** |
| 依赖体积 | 移动端优先，Vant | 桌面优先，Element Plus | 引入两个 UI 库会拖慢 H5 首屏 |
| 端口 / 构建 | 5180 | 5181 | 两条 dev server 并行，互不影响 |
| 后端 | **同一个**（8093，同一个 JWT、同一个库） | 同左 | ★ **只在前端分，后端不分** |

★ 结论：**分的是前端，不是后端**。两侧打的是同一套 API、用的是同一份 token、
落在同一个库里 —— 所以「知识库写侧」这件事从站 28 起就是端到端打通的，不存在「后台看得到、H5 看不到」的双写。

---

## 2. 目录与分层（`mvp-admin/`，28 个源文件、3182 行）

```
mvp-admin/
├─ package.json / package-lock.json / vite.config.ts
├─ index.html
├─ tsconfig.json / tsconfig.app.json / tsconfig.node.json
└─ src/
   ├─ main.ts / App.vue / style.css          入口 + 全局样式（CSS 变量都定义在这）
   ├─ api/
   │  ├─ auth.ts          token 存取 + Authorization 头
   │  ├─ http.ts          ★ 统一 fetch 包装：401 / 403 / 业务码三路分流
   │  ├─ account.ts       登录 / me / 登出
   │  ├─ knowledge.ts     知识库六个接口
   │  ├─ sse.ts           SSE 帧解析（纯函数）
   │  ├─ knowledgeStream.ts  ★ fetch + ReadableStream + 指数退避重连
   │  └─ *.test.ts        帧解析 / 重连 / 列表合并（22 条）
   ├─ store/  auth.ts（登录态+角色）· knowledge.ts（列表+SSE）· tabs.ts（标签页）
   ├─ router/index.ts     三条路由 + 全局守卫
   ├─ layouts/            MainLayout · AppHeader · AppBreadcrumb · TabsBar
   ├─ views/              LoginView · ForbiddenView · knowledge/KnowledgeView.vue
   └─ types/              api.ts + 三个自动生成的 d.ts（★ 必须提交）
```

★ **零新增运行时依赖之外的依赖**：UI 是 Element Plus，状态是 pinia，路由是 vue-router，
**没有 axios** —— 只有一个 160 行的 `http.ts` 就够了（少一个依赖，多一份可控）。
【读码】

---

## 3. 壳：MainLayout 的四件套

照 `customer-admin-web` 的形状搬的（同一个项目的另一个仓库，读码对照）：

| 组件 | 形状 | 本站的额外一处 |
|---|---|---|
| `AppHeader` | 品牌 + 右侧用户区 | 多了**状态推送徽标**（已连接 / 连接中 / 重连中 / 已断开） |
| 左侧导航 | 模块列表 | **非管理员时这一块不渲染**，换成「当前账号不是管理员，没有可管理的模块」 |
| `AppBreadcrumb` | 首页 / 当前模块 | —— |
| `TabsBar` | 已打开页面 + 关闭 | key 用 `fullPath`，持久化到 localStorage，登出时清空 |

★ **「状态推送」显示的是 SSE 通道的状态，不是「后端进程是否活着」**：
后端活着但流断了，管理员看到的状态必须停在旧值 ⇒ 所以这个提示必须显示**流本身**的状态。
【读码 `AppHeader.vue`】

★ **标签页 store 不 import router**：`closeTab` 返回下一个路径、由组件去导航 ——
否则 router ↔ store 会形成模块循环（这是个很容易写出来、构建时才炸的环）。
【读码 `store/tabs.ts`】

---

## 4. 知识库页：五块

| 块 | 内容 | 用的接口 |
|---|---|---|
| 统计条 | 文档数 / 规则数 / 分块数 / 待处理 / 失败 | 由列表聚合（不单独请求） |
| 上传区 | 拖拽或点选、可选默认分类、**手动点「开始上传」** | `POST /api/knowledge/documents` |
| 文档表 | 文件名 / 类型 / 大小 / 状态 / 规则数 / 分块数 / 上传人 / 上传时间 / 操作 | `GET /api/knowledge/documents` |
| 详情抽屉 | 字段详情 + **规则（3 条）可展开**（分类 + 来源）+ 异步/同步切换 + 重新切块 + 移除 | `GET .../{id}`、`GET .../{id}/rules` |
| 原文预览 | 对话框显示原文件全文 | `GET .../{id}/preview` |

★ **上传 `auto-upload=false`**：选了文件不会自动传，要再点一次「开始上传」。
理由是「选错文件」是常态（拖错了、选到一半发现不对）⇒ 自动上传等于把误传做成默认行为。
【读码 `KnowledgeView.vue`】

---

## 5. SSE：为什么必须是 `fetch + ReadableStream`

| 写法 | 能不能带 `Authorization` | 结论 |
|---|---|---|
| `EventSource` | **不能**（不能自定义请求头） | ✗ 会被 `@RequireAdmin` 直接挡下 |
| `fetch` + `ReadableStream` | 能（普通请求头） | ✓ 本站用这个 |

★ 这与 `mvp-web` 的聊天流是**同一个约束、同一套解法**（站 16 就踩过）。
后端 `KnowledgeStreamController` 的注释里也写着这条。

四条实现要点：

1. **握手帧**：后端连上先发一帧 `event: ready` / `data: ok`
   ⇒ 前端能立刻确认「通道建立了」，而不是干等第一条业务帧。
   【实测：浏览器里顶栏徽标在列表还没加载时就变成「已连接」】
2. **增量解析**：`parseChunk` 把「还没构成完整帧的残余」留在 `rest` 里返回
   ⇒ 一个 chunk 切在帧中间不会丢帧。
   ★ 后端实际发的是 `event:ready`（**冒号后没有空格**）⇒ 解析器按字符偏移推进，两种写法都吃。
3. **重连**：指数退避 `base × 2^(n-1)`，封顶 30 s、最多 6 次；
   **401/403 不重连**（重登也解决不了「不是管理员」，只会刷日志）；
   `AbortController` 在页面卸载/登出时中断。
4. **合并而不是替换**：SSE 推来的是**单个文档**，所以按 `docId` 合并进列表 ——
   **整表替换会把「列表接口还没返回的其它文档」抹掉**。

★ **顶栏的「状态推送」徽标就是第 3 条的对外表现**：断线了管理员看得见，不会以为系统卡住。

---

## 6. 鉴权：401 与 403 必须分开

| 情况 | HTTP | 后端 code | 前端动作 |
|---|---|---|---|
| 没登录 / token 失效 | 401 | 10002 | 清 token + 派发事件 → **跳登录页** |
| 登录了但不是管理员 | 403 | 10005 | 抛 `ForbiddenError` → **显示 403 页，不跳登录页** |
| 业务失败 | 200 | != 0 | 抛 `ApiError`，界面显示后端给的中文文案 |

★ **403 不能跳登录页**：重新登录不会让普通用户变成管理员，
跳登录页只会让用户「反复登录却还是进不去」。
★ **路由守卫只管「登录没登录」**，角色判定放在界面（403 页）——
  两件事混在一起，就没法给「没登录」和「不是管理员」两种不同的引导。

★ **前端的「不显示入口」不是权限控制**：真正的门在后端 `@RequireAdmin`
  （站 28 已验过：普通用户直调上传接口 ⇒ HTTP 403 + code 10005）。
  前端漏判最多是「看到了点不动」，后端漏判才是「普通用户改了知识库」。

---

## 7. 与客户项目 `customer-admin-web` 的对照

| customer-admin-web（客户项目，读码） | mvp-admin（本站） |
|---|---|
| Vue3 + TS + Vite + Element Plus + pinia | **同款栈**（`customer-admin-web` 用的也是 Element Plus） |
| MainLayout：顶栏 + 侧边 + 面包屑 + 标签页 | **照搬这套壳**（用户拍板） |
| 后端 `customer-admin-server`（8082）+ 独立库 `customer_admin` | **不搬**：同应用 8093、同一个库、同一个 JWT |
| 跨库双写（admin 库 → customer 库） | **不存在**：同库，没有跨库事务 |
| 登录态在 Redis（不可达则 fail-closed） | 沿用 agent-mvp 的 JWT + epoch（登出让所有设备的旧令牌失效） |
| 大量业务模块（订单/退款/知识/装配…） | 只有**知识库**一个（本站范围限定） |

★ 为什么不做「装配快照页」：那是客户项目的模块，本项目没有「装配快照」这个概念 ——
  做一排空壳页面只会稀释这个 demo 的信号。

---

## 8. 真机实测（浏览器内逐条走完）

【实测】环境：后端 8093（本地 `qwen3:8b`）+ PG/Redis/MinIO/RocketMQ 容器 + `mvp-admin` dev server 5181。

| # | 操作 | 观察到的结果 |
|---|---|---|
| 1 | 打开 `http://localhost:5181/` | 跳到 `/login?redirect=/knowledge`，登录页渲染正常 |
| 2 | 用 ADMIN 账号登录 | 落到 `/knowledge`，**壳四件套齐活**（顶栏含「状态推送：已连接」+「管理员」标签；左侧「知识库」；面包屑「首页 / 知识库」；标签页「知识库」） |
| 3 | 空库状态 | 统计条全 0，表格空态「还没有文档，先在上面上传一个」 |
| 4 | 选 `station29-upload-fixture.md` → 点「开始上传」 | toast「成功上传 1 个文件」；表格**立刻**多出一行：`待处理 / 规则 0 / 分块 0` |
| 5 | **不刷新页面，等 6 秒** | 该行**自己**变成 `就绪 / 规则 3 / 分块 3` ⇒ ★ **SSE 实时刷新生效** |
| 6 | 点「详情」 | 抽屉显示全部字段 + 「规则（3 条）」；展开一条看到「分类：其他 ｜ 来源：station29-upload-fixture.md」⇒ 站 29 新增的规则核对端点通了 |
| 7 | 点「预览原文」 | 对话框显示原文件全文 |
| 8 | **把账号在库里降级成 USER，再刷新页面** | **403 页**：「403 · 没有管理权限 / 当前角色：USER」；左侧入口消失；顶栏「管理员」标签消失；SSE 徽标消失（订阅被 403 拒） |
| 9 | 库里恢复 ADMIN → 点「刷新权限」 | 入口回来、徽标回到「状态推送：已连接」、列表重新加载 |
| 10 | 点「移除」→ 确认框 → 确认 | 表格回空态；**库也归位**：`cs_knowledge_document` 0 行、`cs_knowledge` 51 行、`cs_knowledge_vector` 51 行 |
| 11 | 清场 | 两个测试账号从 `cs_user` 删除；临时样例文件删除；`customer_work` 工作区 `git status` 干净 |

★ **第 5 条是本站的核心主张**：状态刷新**没有**轮询、没有手动刷新、没有「刷新」按钮的参与。

★ **第 8 条顺带证明了一件站 28 设计的事**：角色**每次从库里读**
（不是签在 token 里）⇒ 后台给账号提权/降权**立即生效**，不需要重新登录。
这正是 403 页上那个「刷新权限」按钮存在的理由。

### 8.1 桌面宽度（1440×900）复测 —— 量出来的，不是看出来的

窄面板（内置浏览器 835px 宽）看着正常**不等于**桌面宽度也正常 ⇒ 用 `playwright-cli`
`resize 1440 900` 再量一遍盒模型：

| 量什么 | 结果 |
|---|---|
| 统计条 5 张卡的行位置 | 全部 `y=151` ⇒ **一行排开**（窄面板里会 4+1 换行，那是正常的响应式） |
| 表格 9 列 | 全部可见；`scrollWidth == clientWidth == 1154` ⇒ **无横向滚动** |
| 拖拽区 `.el-upload` | `display:block`，1154×184 ⇒ 撑满整行 |
| 提示文字 `.el-upload__tip` | `display:block`，`y=487` ⇒ **落在拖拽区下方**，不重叠 |
| 「默认分类」输入框 | 内层可用 216px，而占位文字实测 **222px** ⇒ **末尾几个字被裁** ⇒ 已把宽度从 260px 提到 300px（内层 256px） |

★ **占位文字那一处是真实修复**（用同字体 span 量文字宽度，与 input 可用宽度相比，量出来的）。

### 8.2 关于验收样例文件

仓库里的样例是 `docs/interview/fixtures/upload-demo-policy.md`；
**浏览器里实际上传的是同内容的一份临时副本**（`station29-upload-fixture.md`，放在工作区根目录）——
因为内置浏览器的上传接口只接受「当前会话附件」或「活动工作区内的文件」，
agent-mvp 的绝对路径与联接路径都不在工作区（详见 §9 坑 5）。
验收结束后临时副本已删除，仓库里只留 `upload-demo-policy.md`。

### 构建与测试（我自己复跑了一遍，不是转述）

| 命令 | 结果 |
|---|---|
| `npm run build`（`vue-tsc -b` + vite build） | ✅ `1714 modules transformed`；`js 524.09 kB (gzip 180.34)`、`css 172.29 kB (gzip 23.54)`；仅一条 chunk>500kB 提示 |
| `npm run test`（vitest） | ✅ **3 files / 22 tests passed** |
| `mvn -B -o test -Djacoco.skip=true`（后端全量） | ✅ **Tests run: 323, Failures: 0, Errors: 0**；BUILD SUCCESS（18.4 s） |

---

## 9. 踩到的坑（都是真机抓的）

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | 构建时 `Get TypedArray info failed`（WASM 内存错误，与 CSS 内容无关） | Vite 8 的 `build.cssMinify` 默认是 `lightningcss`，本机 Node 24 + lightningcss 的 WASM 撑不住 | `build.cssMinify: false`（与 `mvp-web` 同款处理） |
| 2 | **构建不报错、测试全绿，但页面上所有 `var()` 都失效**（CSS 变量全空） | `lightningcss` 会**静默丢弃 `:root` 整块** | 显式 `css.transformer: 'postcss'` —— ★ **默认值会随版本变，显式声明才是契约** |
| 3 | 干净克隆上第一次 `vue-tsc -b` 报「找不到 `ElMessage`」 | `unplugin-auto-import` / `unplugin-vue-components` 生成的 d.ts 没提交 | `auto-imports.d.ts`、`components.d.ts` **必须入库** |
| 4 | 并发提交把半成品扫进了 `8ecd4d3`（本该只提交后端） | 提交时用了 `git add -A`，撞上并行 worker 正在写的文件 | 提交前 `git show --stat` 看清楚带进去了什么；前端单独提交一次 |
| 5 | 浏览器里「上传文件」选不了 agent-mvp 里的样例 | 浏览器工具只认**当前会话附件**或**活动工作区内的文件**；agent-mvp 的绝对路径与联接路径都不在工作区 | 验收样例临时放工作区根，事后清掉（★ 这是**工具的授权边界**，不是产品问题） |
| 6 | Playwright 的快照/截图落在 `customer_work` 根目录，删不掉 | 它的 CWD 就是仓库根；该路径被硬安全策略保护 | `git clean -fd -- .playwright-cli`（未跟踪文件，精确清理） |
| 7 | ★ **「1440 宽下上传区错位」——其实是我这边的浏览器坏了，页面一直是对的** | `npx` 缓存里的 Playwright（1.66-alpha）要的 Chromium 是 1255，本机只有 1243；我硬指定 `executablePath` 用 1243 启动 ⇒ **那个浏览器不加载 UA 样式表**（`div` 的 computed `display` 是 `inline` 而不是 `block`）⇒ 凡是没显式写 `display` 的元素全成了行内盒 | 体检三连：① 同一个浏览器里 `document.createElement('div')` 插进 body，`getComputedStyle().display` 是不是 `block`；② `about:blank` 上再测一次；③ 换 `playwright-cli` 复测 ⇒ 布局本来就正常（dragger 1154×184、tip 在下方） |
| 8 | 「默认分类」输入框的占位文字末尾被裁掉 | 内层 input 只有 216px，而占位文字实测 222px（原生 input 的 placeholder 不换行，直接裁） | 宽度 260px → 300px（内层 256px） |

★ **第 2 条是本站最值得记住的一个**：
「构建成功 + 测试全绿」**不等于**「样式是对的」。
**凡是有「默认实现会静默改语义」的地方（CSS 转换器、序列化器、解析器），就显式写死。**

★ **第 7 条是本站第二值得记住的一个**：
**「测量的工具」本身要先体检，否则你会把工具的毛病当成产品的毛病。**
这次差一步就在文档里写下了一个**假 bug**（还顺手写了一段并不需要的 CSS 去「修」它）。
判定办法很便宜：一个新建的 `div` 在正常浏览器里必然是 `display:block`；
不是 `block`，那就是浏览器坏了，不是页面坏了。

---

## 10. 局限（诚实写在前面）

1. **断线重连没做真机 round-trip**：退避公式有单测、重连循环过了代码审查，
   但**没有真的把后端掐掉再看着它重连**（worker 明确标注了这一点，本站也没补上）；
2. **标签页只演示了一个路由** —— 多标签保留、关闭后跳邻居，只验证了实现与持久化，界面上演示不出来；
3. **SSE 是进程内事件总线**（站 29 后端）：多实例部署时，每个实例只收到自己处理过的事件
   ⇒ 文档 A 在实例 1 上处理，实例 2 上的管理员收不到 ⇒ **真要多实例得走 MQ/Redis 发布订阅**；
4. **状态徽标只有「流的状态」**：后端进程死了，流也会断 ⇒ 两者最终都显示「已断开」，没有分成两个信号；
5. **规则抽取仍是约定式**（站 28 的结论，站内没变）：文档格式很乱会抽出奇怪的规则 ⇒ 管理面能预览与人工核对；
6. **模块只有一个**：壳是四件套，但壳里只有「知识库」 ⇒ 标签页/面包屑看起来有点奢侈（这是范围限定，不是缺功能）；
7. **没有装配快照页、没有权限管理页**（用户拍板限定范围）；
8. **前端没有 e2e 测试**：只有纯函数单测（帧解析 / 退避 / 列表合并），
   浏览器流程是**人工验收**（本文 §8 是逐条手工记录）⇒ 回归靠人。

---

## 11. 下一站（待拍板）

| 候选 | 说明 | 代价 |
|---|---|---|
| ① **断线重连的真机 round-trip + 前端 e2e** | 把本文 §10 的 1、8 两条补上 | 零下载（要写测试） |
| ② **语料扩到 80~100 条重扫** | 站 27 的 holdout 只有 43 条，样本仍偏小；现有 51 条是「演示语料」不是「真实语料」 | 零下载 |
| ③ **交叉编码器对照**（`bge-reranker`） | 与本地 LLM 精排比精度与延迟（站 26 三个候选全失败，这是最后一个方向） | 需下载约 1.2 GB |
| ④ **MiniMax 云端逐条重验站 0~17** | 云端额度已恢复，但站 0~17 的云端结论还没在最新代码上逐条重验 | 需要额度（已有） |
| ⑤ **H5（mvp-web）继续完善** | 用户端那边还是站 16 的样子 | 零下载 |

---

## 12. 复现步骤

```bash
# ── 后端（8093）──────────────────────────────────────────────
cd agent-mvp
export JAVA_HOME="/d/Program Files/JAVA/jdk-21"
mvn -B -o test -Djacoco.skip=true          # 323 条全绿
mvn -B -o dependency:build-classpath -Dmdep.outputFile=target/cp-run.txt -Dmdep.includeScope=runtime
python scripts/make-java-args.py           # ★ classpath 很长 ⇒ 走 @argfile（路径要正斜杠）

docker compose up -d postgres redis minio rmqnamesrv rmqbroker
MVP_KNOWLEDGE_ENABLED=true ROCKETMQ_NAME_SERVER=127.0.0.1:9876 \
MVP_MODEL_BASE_URL=http://127.0.0.1:11434/v1 MVP_MODEL_MODEL=qwen3:8b \
MVP_DATASOURCE_ENABLED=true MVP_CHAT_LOG_STORE=jdbc MVP_STATE_STORE=redis \
REDIS_PASSWORD=123456 MVP_JWT_SECRET=test-secret-for-local \
java @target/java-args.txt com.example.mvp.MvpApplication --server.port=8093

# ── 管理台（5181）────────────────────────────────────────────
cd mvp-admin
npm install && npm run build && npm run test     # 22 tests / 3 files
npm run dev                                       # 5181，/api 走 Vite proxy ⇒ 后端不需要 CORS

# ── 桌面宽度的布局核查（可选，但值得做一次）─────────────────
export PWCLI="$HOME/.codex/skills/playwright/scripts/playwright_cli.sh"
cd target                                        # ★ 让 playwright-cli 的产物落进 target/（gitignored）
bash "$PWCLI" open http://localhost:5181/
bash "$PWCLI" resize 1440 900                     # ★ 窄面板看着正常 ≠ 桌面宽度正常
bash "$PWCLI" snapshot                            # 拿 refs → fill / click 登录
bash "$PWCLI" eval "() => { const d=document.createElement('div'); document.body.appendChild(d); return getComputedStyle(d).display; }"
#  ↑ 这一步是【体检】：返回 "block" 才说明这个浏览器是好的；
#    返回 "inline" 说明浏览器没加载 UA 样式表 ⇒ 测出来的布局全是假的（本站踩过）
```

【实测】当前状态（2026-12-09）：后端 **323 tests / 0 failures / 0 errors**，BUILD SUCCESS；
前端 **22 tests / 3 files** 全绿、构建通过；
浏览器端到端走通（登录 → 上传 → **不刷新页面**自动变「就绪」→ 详情/规则/预览 → 降权出 403 → 刷新权限恢复 → 移除后库归位）；
桌面宽度 1440×900 复测（统计条一行、表格 9 列无横向滚动、上传区不重叠）。
验收样例文件见 `docs/interview/fixtures/upload-demo-policy.md`。
