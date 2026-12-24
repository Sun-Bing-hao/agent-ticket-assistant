# 企业级 Multi-Agent AI 智能客服与工单协同系统（AI Ticket Assistant）

AI Ticket Assistant 是一个面向电商客服、工单与订单协同场景的 **Java 后端 AI-Native** 项目。系统采用 **DDD 四层架构**，基于 **Spring Boot 3.3 + Spring WebFlux + Spring Data JPA + MySQL 8.4 + Redis + Flyway** 构建：在接入层通过 Netty SSE 实现低延迟流式状态推送与滑动窗口限流，在编排层实现 Intent / Order / Knowledge 多 Agent 并行协同、受控 Tool Calling 安全边界与 Human-in-the-Loop 下单二次确认状态机，并通过 Redis + Lua 脚本落地多轮对话记忆、事务外分布式幂等锁与热点商品缓存。

---

## 核心架构亮点

- **DDD 四层整洁架构 + 多模型端口适配（Ports & Adapters）**
  - 严格划分 `interfaces` / `application` / `domain` / `infrastructure` 四层，通过 `AiClientPort` 解耦底层大模型，原生支持 **DeepSeek（`deepseek-chat` JSON Output 模式）**、通义千问 Qwen、Claude 及本地规则降级（Fallback）。
- **WebFlux 非阻塞接入 + 阻塞 JPA 线程池隔离（`BlockingExecutor`）**
  - 针对 WebFlux（Netty EventLoop）与阻塞 JDBC/JPA 混用场景，封装统一的 `BlockingExecutor` 将所有 REST 与工作流阻塞操作调度至 `Schedulers.boundedElastic()`，内置 `Schedulers.isInNonBlockingThread()` 运行时防泄漏断言，确保不阻塞 Netty IO 线程且完整保留 Spring `@Transactional` 线程上下文。
- **Multi-Agent 并行编排与受控 Tool Calling 安全边界**
  - `IntentAgent` 负责意图识别与参数抽取；针对订单与售后复合咨询（`ORDER_AND_KNOWLEDGE`），通过 Reactor `Mono.zip` 并行调度 `OrderAgent` 与 `KnowledgeAgent`，配合线程安全的 `WorkflowTrace` 追踪全链路耗时。
  - AI 仅输出受控工具调用 JSON，严禁直接写库；所有业务动作经 `ToolDispatcher` 白名单校验、执行与 `tool_invocations` 审计落库。
- **Human-in-the-Loop 下单二次确认状态机 + 事务外层分布式幂等锁**
  - 购买意图仅生成 10 分钟有效期的 `PENDING` 待确认单（不自动扣款）；用户点击确认时，在 `@Transactional` 事务边界**之外**通过 Redis `SET NX PX` 获取互斥锁，并在事务提交**之后**通过 Lua 脚本校验 UUID Token 原子解锁，彻底消除并发连点导致的重复创单与库存超扣风险。
- **Redis 四大核心高并发与有状态能力（均含本地内存高可用降级）**
  1. **多轮对话滑动窗口记忆**：Redis `List` + Lua 脚本单次 RTT 原子执行 `RPUSH + LTRIM + PEXPIRE`（默认保留最近 5 轮、30 分钟滑动续期），支持跨轮次代词指代消解（如先问“699 的衣服是什么”，下一句说“帮我买一件它”自动解析商品 `CLOTH-COAT-009`）。
  2. **确认下单分布式互斥幂等锁**：`SET key token NX PX` + Lua 归属校验解锁，并发重入快速返回 `409 Conflict`。
  3. **LLM 接口滑动时间窗限流**：基于 Redis `ZSet` + Lua 脚本实现精确滑动窗口限流（消除固定窗口边界双倍突发流量），输出 `X-RateLimit-Remaining` 与 `429 Too Many Requests`（含精确 `Retry-After`）。
  4. **热点商品目录 Cache-Aside 缓存**：`@Primary` 装饰器无侵入包装 JPA 仓储，采用 `600s + 0~120s` 随机抖动 TTL（防缓存雪崩）与 `60s` `__NULL__` 空值哨兵（防缓存穿透）。

---

## 技术栈

| 领域 | 技术选型 |
| :--- | :--- |
| **后端核心** | Java 17、Spring Boot 3.3.6、Spring WebFlux (Reactor Netty + SSE)、Spring Data JPA、Bean Validation |
| **数据与缓存** | MySQL 8.4、Flyway（版本化迁移 V1~V5）、Spring Data Redis (Lettuce + Lua Scripts) |
| **AI 与检索** | `AiClientPort`（DeepSeek / Qwen / Anthropic / Fallback）、Multi-Agent 编排、ToolDispatcher、本地 BM25 + ChromaDB 适配器 |
| **前端展现** | React 18、TypeScript、Vite（Docker `node:20-alpine` 热更新容器）、TailwindCSS、Zustand、EventSource |
| **工程与测试** | JUnit 5、Reactor `StepVerifier`、`WebTestClient`、Mockito、Vitest、Docker Compose、SpringDoc OpenAPI |

---

## 项目目录结构

```text
ai-ticket-assistant/
├── docker-compose.yml                 # MySQL 8.4 / Redis / ChromaDB / Backend / Node 20 Frontend 编排
├── .env.example                       # 环境变量模板（默认对接 DeepSeek）
├── backend/
│   ├── pom.xml
│   └── src/main/java/com/example/aiticketassistant/
│       ├── interfaces/
│       │   ├── sse/                   # AssistantStreamController（SSE 流式推送 + 滑动窗限流）
│       │   └── rest/                  # 商品、订单、工单、知识检索、会话历史、确认下单（外层分布式锁）、全局异常处理
│       ├── application/
│       │   ├── assistant/             # AssistantWorkflowService（Mono.zip 并行 Agent 编排 + 会话记忆读写）
│       │   ├── agent/                 # IntentAgent / OrderAgent / KnowledgeAgent / AiClientPort
│       │   ├── memory/                # ConversationMemoryPort / ConversationTurn 多轮记忆端口
│       │   ├── support/               # BlockingExecutor / DistributedLockPort / RateLimiterPort
│       │   ├── tool/                  # ToolDispatcher、ToolRegistry 及 6 个受控业务工具
│       │   └── order/                 # CreateOrderConfirmationService / ConfirmOrderService（事务创单与库存预留）
│       ├── domain/                    # order / catalog / customer / ticket / knowledge / agent / shared 领域层
│       └── infrastructure/
│           ├── ai/                    # DeepSeek / Qwen / Anthropic / Fallback 适配器
│           ├── redis/                 # Redis Lua 多轮记忆、分布式锁、ZSet 滑动窗限流、Cache-Aside 商品缓存
│           ├── knowledge/             # BM25 检索与 Chroma 客户端适配
│           └── repository/            # JPA 领域仓储与工具调用审计实现
└── frontend/                          # React + Zustand 多轮会话工作台（支持容器内 Vite HMR 热更新）
```

---

## 核心业务与并发控制链路

```mermaid
sequenceDiagram
    participant U as React 前端 (EventSource)
    participant S as AssistantStreamController
    participant R as Redis (Lua Scripts)
    participant W as AssistantWorkflowService
    participant A as Intent / Order / Knowledge Agents
    participant T as ToolDispatcher + MySQL

    U->>S: GET /assistant/stream?message=...&sessionId=...
    S->>R: ZSet Lua 滑动窗口限流校验
    R-->>S: allowed=true (X-RateLimit-Remaining)
    S->>W: 订阅 Flux<AssistantEvent> (boundedElastic 隔离)
    W->>R: LRANGE 读取最近 5 轮会话记忆
    W->>A: IntentAgent (注入历史上下文 + DeepSeek JSON 路由)
    A-->>W: ToolCall (如 CREATE_ORDER / QUERY_ORDER + SEARCH_KNOWLEDGE)
    W->>T: 白名单校验 + 执行业务工具 + 记录 tool_invocations
    par Mono.zip 并行上下文分析
        W->>A: OrderAgent 订单状态诊断
    and
        W->>A: KnowledgeAgent RAG 知识合成
    end
    W->>R: Lua 原子执行 RPUSH + LTRIM + PEXPIRE 保存本轮对话
    W-->>U: SSE 分阶段推送 workflow / tool / sources / confirmation / final / trace
```

---

## 本地实测指标（Windows + Java 17 + MySQL 8.4 + Redis 8.8 + DeepSeek API）

| 测试场景 | 实测结果 | 说明 |
| :--- | :--- | :--- |
| **商品目录查询 `GET /products`** | 冷读平均 **`13.86 ms`** → Redis 命中平均 **`4.37 ms`**（P50 `4.15 ms`，P95 `5.79 ms`） | Cache-Aside 命中后响应延迟降低 **`68.5%`**，带 `600s + 0~120s` 随机 TTL 抖动 |
| **知识库检索 `GET /knowledge/search`** | 平均 **`43.39 ms`**（P50 `41.64 ms`，P95 `68.62 ms`） | 20 次连续多词条 BM25 混合检索实测 |
| **SSE 首帧状态推送（TTFE）** | **`7.41 ms`** | 建连后 `7.4 ms` 内即推送 `workflow_started`，消除前端同步白屏等待 |
| **直连 DeepSeek 流式首字耗时（TTFT）** | **`1.68 s`**（`1680.65 ms`） | `deepseek-chat` 端到端首字流式返回时间 |
| **复合意图双 Agent 并行加速** | 串行需 `4881.4 ms` → `Mono.zip` 并行实测 **`3000.3 ms`** | `OrderAgent` (`3.00s`) 与 `KnowledgeAgent` (`1.88s`) 并发执行，阶段耗时缩短 **`38.5%`** |
| **8 并发确认下单幂等压测** | **`1 个 200 OK` + `7 个 409 Conflict`** | 同一确认单 8 并发提交，零重复创单、零库存超扣 |
| **ZSet 滑动窗限流拦截** | 前 15 次 `200 OK`，第 16/17 次精准 **`429 Too Many Requests`** | 429 限流快速拒绝平均耗时 **`7.73 ms`**，返回精确 `Retry-After` |

---

## 快速启动指南

### 1. 配置 `.env`

复制环境变量模板并填入你的 `DEEPSEEK_API_KEY`（未配置真实 Key 时也可将 `AI_PROVIDER` 设为 `fallback` 走本地规则链路）：

```bash
cp .env.example .env
```

```dotenv
AI_PROVIDER=deepseek
DEEPSEEK_API_KEY=sk-xxxxxxxxxxxxxxxxxxxxxxxx
DEEPSEEK_MODEL=deepseek-chat
DEEPSEEK_BASE_URL=https://api.deepseek.com
VITE_API_BASE_URL=http://localhost:18080
```

### 2. 启动方式 A：本地调试 Java 后端 + Docker 运行中间件与 Node 前端（推荐开发使用）

宿主机无需安装 Node.js，前端直接运行在 `node:20-alpine` 热更新容器中：

```bash
# 1. 启动 MySQL、ChromaDB、Node 前端容器（若已有本地 Redis 容器可直接复用，或一并启动 redis）
docker compose up -d --build mysql chromadb redis frontend

# 2. 以 local profile 启动后端（监听 18080，自动执行 Flyway V1~V5 迁移）
cd backend
mvn -s settings.xml spring-boot:run -Dspring-boot.run.profiles=local
```

### 3. 启动方式 B：Docker Compose 全栈一键启动

```bash
docker compose up -d --build
```

### 4. 服务端口一览

| 服务 | 访问地址 |
| :--- | :--- |
| **前端工作台（支持多轮会话）** | http://localhost:5173 或 http://localhost:15173 |
| **后端 API** | http://localhost:18080 |
| **Swagger OpenAPI 文档** | http://localhost:18080/swagger-ui.html |
| **健康检查** | http://localhost:18080/actuator/health |
| **MySQL 8.4** | `localhost:13306`（账号/密码：`app` / `app`） |

---

## 推荐多轮与业务测试话术

1. **多轮指代消解 + 安全下单确认**（同一会话内依次发送）：
   - 第 1 轮：`价格刚好699的衣服是什么`（RAG 检索定位 `CLOTH-COAT-009` 羊毛混纺大衣并写入 Redis 会话）
   - 第 2 轮：`帮我买一件它`（自动从 Redis 会话解析“它”指代 `CLOTH-COAT-009`，弹出 ¥699 二次确认卡片）
2. **复合意图双 Agent 并行诊断**：
   - `我的订单 ORD-1001 支付成功但订单异常怎么办`（同时触发 `QUERY_ORDER` + `SEARCH_KNOWLEDGE`，`OrderAgent` 与 `KnowledgeAgent` 并行分析）
3. **订单与工单操作**：
   - `帮我查一下我的订单`
   - `帮我创建支付失败工单`

---

## 运行单元测试

```bash
# 后端全量单元测试（41 个测试用例：覆盖 Agent、工作流并行度、线程隔离、Redis 四大组件及降级、全局异常处理）
cd backend && mvn -s settings.xml test

# 容器内前端单元测试与 TypeScript 类型检查
docker exec ai-ticket-frontend npm test
docker exec ai-ticket-frontend npx tsc -b
```
