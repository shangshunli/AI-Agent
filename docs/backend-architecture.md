# AI Agent 后端架构、业务流程与核心代码解读

> 适用范围：`backend` 模块（Spring Boot 3.3.13 / JDK 17）。
> 文档基于当前代码状态编写，引用路径均为相对 `backend/src/main/java/com/nexi/aigent/` 的路径。

---

## 1. 项目概览

后端是一个**通用 Agent 智能体服务**：对外暴露 REST + SSE 接口，内部用 ReAct 循环驱动大模型与工具协作，直到产出最终答案。

| 项 | 内容 |
| --- | --- |
| 框架 | Spring Boot 3.3.13（`spring-boot-starter-web`、`spring-boot-starter-validation`） |
| 响应式 | 仅用 `reactor-core` 的 `Flux` 做流式适配，不引入 WebFlux |
| 大模型接入 | 自研 `LlmClient` 抽象层；已实现 OpenAI 兼容协议客户端（Token Plan）与 DashScope 原生客户端（默认关闭） |
| 会话存储 | 内存（`ConcurrentHashMap`），一期不落库 |
| 工具 | 内置 `calculator`、`get_current_time` 两个工具，按接口可扩展 |
| 并发 | SSE 请求投递到 `agentTaskExecutor` 线程池（核心 4 / 最大 16 / 队列 64） |
| 依赖 | `dashscope-sdk-java:2.23.8`（原生客户端）、Jackson（JSON）、JDK `HttpClient`（Token Plan 客户端） |

### 1.1 目录结构

```text
com.nexi.aigent
├── AiAgentApplication.java          启动类（@SpringBootApplication + @ConfigurationPropertiesScan）
├── api/                             接口层：Controller、SSE、异常处理、DTO
│   ├── AgentController.java         对话（同步/流式）+ 会话管理
│   ├── ModelController.java         模型清单
│   ├── GlobalExceptionHandler.java  统一异常 → ErrorResponse
│   ├── StreamClosedException.java   客户端断开信号
│   └── dto/                         AgentChatRequest、SessionDetail
├── agent/                           编排层：ReAct 循环与事件模型
│   ├── AgentExecutor.java           核心循环
│   ├── AgentEvent / AgentEventType / AgentEventSink
│   └── AgentRequest / AgentResult / AgentStep / ToolInvocation
├── llm/                             接入层：供应商无关的统一模型
│   ├── LlmClient / LlmRegistry / DefaultLlmRegistry
│   ├── ChatRequest / ChatMessage / ChatResponse / ChatChunk / ChatChunkCollector
│   ├── ModelDescriptor / Provider / Role / ToolSpec / ToolCall / ToolCallDelta / Usage / LlmException
│   ├── tokenplan/TokenPlanLlmClient.java   OpenAI 兼容协议实现
│   └── qwen/QwenLlmClient.java             DashScope 原生协议实现
├── tool/                            工具层
│   ├── AgentTool / ToolRegistry / DefaultToolRegistry / ToolResult
│   └── impl/CalculatorTool、impl/CurrentTimeTool
├── store/                           会话层
│   ├── ConversationStore / InMemoryConversationStore / SessionSummary
└── config/                          配置
    ├── AgentProperties / TokenPlanProperties / QwenProperties
    └── ExecutorConfig / WebConfig
```

### 1.2 分层与依赖方向

```text
            ┌──────────────────────────────┐
            │  api（Controller / SSE / DTO）│
            └──────────────┬───────────────┘
                           │ 依赖
            ┌──────────────▼───────────────┐
            │  agent（AgentExecutor 编排）  │
            └──┬───────────┬───────────┬───┘
               │           │           │
     ┌─────────▼──┐  ┌─────▼──────┐  ┌─▼──────────┐
     │ llm 接入层  │  │ tool 工具层 │  │ store 会话 │
     └────────────┘  └────────────┘  └────────────┘
               ▲
     ┌─────────┴──────────┐
     │ config（配置绑定）   │
     └────────────────────┘
```

依赖单向向下：`api → agent → (llm | tool | store)`。`llm` 包不依赖 `agent`/`api`，因此接入层可独立复用；`tool` 只依赖 `llm` 的 `ToolSpec`（工具描述要给模型看），不反向依赖编排层。

---

## 2. 领域模型

全部使用 Java `record`，不可变 + 紧凑构造器做防御性拷贝。

| 类型 | 职责 |
| --- | --- |
| `ChatMessage(Role, content, toolCalls, toolCallId, name, reasoning)` | 供应商无关的消息；`system/user/assistant/tool` 四个静态工厂 |
| `ChatRequest(model, messages, tools, temperature, maxTokens)` | 一次模型调用入参 |
| `ChatResponse(content, reasoning, toolCalls, finishReason, usage)` | 一次完整（非流式）响应 |
| `ChatChunk(delta, reasoningDelta, toolCallDeltas, finishReason)` | 流式分片 |
| `ToolCall(id, name, arguments)` / `ToolCallDelta(index, id, name, argumentsDelta)` | 工具调用（完整 / 增量） |
| `ToolSpec(name, description, parameters)` | 给模型看的工具描述（JSON Schema） |
| `ModelDescriptor(provider, providerDisplayName, model, displayName, supportsTools, supportsStream)` | 前端下拉展示用 |
| `AgentRequest(provider, model, prompt, sessionId, maxIterations)` | 编排层入参 |
| `AgentStep(iteration, thought, toolCalls)` / `ToolInvocation(id, name, arguments, output, success, durationMs)` | 每轮轨迹 |
| `AgentResult(sessionId, answer, steps, iterations, reachedLimit)` | 同步接口返回值 |
| `AgentEvent(type, data)` + `AgentEventSink` | 流式事件与回调 |

---

## 3. 业务流程

### 3.1 接口清单

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/models` | 所有已接入供应商的可用模型（默认模型排最前） |
| POST | `/api/agent/chat` | 同步对话，返回 `AgentResult` |
| POST | `/api/agent/chat/stream` | SSE 流式对话，事件见 3.3 |
| GET | `/api/agent/sessions` | 会话列表（按更新时间倒序） |
| GET | `/api/agent/sessions/{id}` | 会话消息明细 |
| DELETE | `/api/agent/sessions/{id}` | 清空会话（204） |

### 3.2 同步对话流程

```text
前端 POST /api/agent/chat
   └─ AgentController.chat
        ├─ @Valid 校验 AgentChatRequest（provider 非空、prompt 非空且 ≤8000、maxIterations 1~10）
        ├─ 无 sessionId 时生成 UUID
        └─ AgentExecutor.run(AgentRequest)
             ├─ registry.resolve(provider, model)   校验模型可用，model 为空取默认
             ├─ registry.client(provider)           取对应 LlmClient
             ├─ 组装 messages = [system] + store.load(sessionId) + [user]
             └─ ReAct 循环（见 3.4）
                  └─ store.append(sessionId, 本轮新增消息)
                  └─ 返回 AgentResult
```

### 3.3 流式对话流程（SSE）

```text
前端 POST /api/agent/chat/stream
   └─ AgentController.stream
        ├─ new SseEmitter(agent.timeout = 120s)
        ├─ executor.execute(...)   异步线程执行，不阻塞 Tomcat 线程
        │    └─ AgentExecutor.runStream(request, sink)
        │         ├─ ITERATION   {iteration, maxIterations}
        │         ├─ REASONING   {delta}           思考过程增量
        │         ├─ TOKEN       {delta}           回答增量
        │         ├─ TOOL_CALL   {iteration,id,name,arguments}
        │         ├─ TOOL_RESULT {id,name,success,output,durationMs}
        │         ├─ DONE        {sessionId,answer,iterations,reachedLimit}
        │         └─ ERROR       {message}          执行异常时
        │    └─ emitter.complete()
        └─ 立即返回 SseEmitter
```

事件名以小写形式写入 SSE 的 `event:` 字段（`iteration` / `token` / `reasoning` / `tool_call` / `tool_result` / `done` / `error`），前端按事件名分派。

客户端断开时，`emitter.send` 抛 `IOException`/`IllegalStateException`，被包装成 `StreamClosedException` 向上抛出，`AgentController` 捕获后**静默终止**（`log.debug`），避免刷错误日志。

### 3.4 ReAct 循环（核心流程）

```text
iterations = 0, consecutiveFailures = 0
while (iterations < maxIterations):
    iterations++
    emit ITERATION
    response = callModel(messages + tools)        # 流式时边收边发 REASONING/TOKEN
    toolCalls = withUniqueIds(response.toolCalls, iterations)
    messages += assistant(content, toolCalls, reasoning)

    if toolCalls 为空:
        answer = response.content                  # 模型给出最终答案，结束
        break

    for call in toolCalls:
        emit TOOL_CALL
        result = tools.execute(call.name, call.arguments)
        emit TOOL_RESULT
        messages += tool(call.id, call.name, result.output)
    steps += AgentStep(iterations, content, invocations)

    consecutiveFailures = anySuccess ? 0 : consecutiveFailures + 1
    if consecutiveFailures >= 3:
        answer = content 或 "工具连续调用失败，已中止。"
        break

    if iterations == maxIterations:
        reachedLimit = true
        finalResponse = callModel(messages, tools=[])   # 不带工具的"收尾"调用
        answer = finalResponse.content

store.append(sessionId, produced)
emit DONE
```

三个边界处理：

1. **正常结束**：模型不再返回工具调用 → 直接取 `content` 作为答案。
2. **连续失败熔断**：连续 3 轮所有工具都失败 → 用最后一轮文本或固定文案收尾，避免空转。
3. **轮次上限**：`maxIterations`（默认 5，请求可覆盖 1~10）用尽时，再做一次**不带工具**的收尾调用，让模型基于已有工具结果给出答案，同时 `reachedLimit=true` 告知前端。

### 3.5 会话管理流程

- `InMemoryConversationStore` 用 `ConcurrentHashMap<String, Session>` 保存会话；`Session` 内部 `ArrayList` + `synchronized` 方法保证同一会话的追加/快照/摘要互斥。
- 会话标题取**第一条 USER 消息**前 30 个字符，超出补 `...`；无用户消息时为"新会话"。
- `list()` 按 `updatedAt` 倒序，供左侧会话历史展示。
- 每次 Agent 执行结束时调用 `append(sessionId, produced)`，只写入本轮**新增**的消息（user + assistant + tool），不重复写历史。

---

## 4. 核心代码解读

### 4.1 AgentExecutor —— 编排核心

`agent/AgentExecutor.java`

**依赖注入**：`LlmRegistry`（选模型/取客户端）、`ToolRegistry`（工具清单与执行）、`ConversationStore`（历史）、`AgentProperties`（默认轮次、超时、系统提示词）。

**循环骨架**（`AgentExecutor.java:69`）：

```java
while (iterations < maxIterations) {
    iterations++;
    emit(sink, AgentEventType.ITERATION, Map.of("iteration", iterations, "maxIterations", maxIterations));

    ChatResponse response = callModel(client,
            new ChatRequest(model.model(), messages, tools.specs(), null, null), sink);
    List<ToolCall> toolCalls = withUniqueIds(response.toolCalls(), iterations);
    ChatMessage assistantMessage = ChatMessage.assistant(response.content(), toolCalls, response.reasoning());
    messages.add(assistantMessage);
    produced.add(assistantMessage);

    if (toolCalls.isEmpty()) {
        answer = safe(response.content());
        break;
    }
    // ... 执行工具、回填 tool 消息、记录 AgentStep
}
```

要点：

- `messages` 是**工作上下文**（system + 历史 + 本轮新增），`produced` 是**本轮新增**，两者分开，避免把历史重复写入存储。
- `withUniqueIds`（`AgentExecutor.java:139`）给模型未返回 id 的工具调用补 `call_<轮次>_<序号>`，保证后续 `tool` 消息的 `tool_call_id` 能与 `assistant.tool_calls` 对应——这是 OpenAI 兼容协议对工具消息的硬性要求。
- `callModel`（`AgentExecutor.java:150`）用 `sink == null` 区分同步/流式：同步直接 `client.chat()`；流式则用 `ChatChunkCollector` 聚合，同时把 `reasoningDelta` / `delta` 实时 `emit` 出去，最后 `blockLast()` 拿完整响应。**同步与流式共用同一套循环逻辑**，只是事件出口不同。

### 4.2 LlmClient 抽象与注册表

`llm/LlmClient.java`

```java
public interface LlmClient {
    Provider provider();
    List<ModelDescriptor> models();   // 未配置凭证时返回空列表
    String defaultModel();
    ChatResponse chat(ChatRequest request);
    Flux<ChatChunk> stream(ChatRequest request);
}
```

`DefaultLlmRegistry` 通过构造器注入 `List<LlmClient>` 自动收集所有实现（`@Component` + `@ConditionalOnProperty` 控制开关），放入 `EnumMap<Provider, LlmClient>`：

- `listModels()`：汇总所有客户端的模型，并把每个客户端的默认模型排到前面（`sorted(comparing(d -> !d.model().equals(client.defaultModel())))`）。
- `resolve(provider, model)`：校验模型是否在清单内，model 为空则取默认模型；不合法抛 `LlmException`。
- 注意 `resolve()` 每次请求都会调用 `client.models()`，因此 Token Plan 客户端对 `/models` 的发现结果做了 `volatile` 缓存。

**新增供应商只需三步**：实现 `LlmClient` → 加 `@Component`（可用 `@ConditionalOnProperty` 做开关）→ 在 `Provider` 枚举里加一项。编排层与接口层零改动。

### 4.3 TokenPlanLlmClient —— OpenAI 兼容协议实现

`llm/tokenplan/TokenPlanLlmClient.java`

不引入任何第三方 SDK，直接用 JDK `HttpClient` + Jackson 手写协议适配，是接入层里最"重"的一个类。

**（1）客户端构建**（`TokenPlanLlmClient.java:67`）

```java
this.httpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(10))
        .build();
```

固定 HTTP/1.1：默认的 HTTP/2 升级在部分网关下会出现流被重置（`Connection reset`）。

**（2）模型发现与缓存**

```java
public List<ModelDescriptor> models() {
    if (!StringUtils.hasText(properties.getApiKey())) return List.of();   // 无凭证 → 空列表
    if (!properties.getModels().isEmpty()) return 配置清单;
    List<ModelDescriptor> cached = discovered;                            // volatile 缓存
    if (cached == null) { cached = discover(); discovered = cached; }
    return cached;
}
```

`discover()` 调 `GET /models`，并用关键字过滤掉非对话模型（`image/video/audio/tts/asr/realtime/wan`）。

**（3）请求体构造 `toBody` / `toMessage`**

按 OpenAI 协议拼装 `model`、`stream`、`messages`、`temperature`、`max_tokens`、`tools`（`[{type:"function",function:{name,description,parameters}}]`）+ `tool_choice:"auto"`；`tool` 角色消息带 `tool_call_id` 与 `name`。

> **设计取舍**：`ChatMessage.reasoning` 会被持久化进会话，但 `toMessage` **不会**把思考过程回传给模型——避免部分兼容网关因未知字段报错。

**（4）非流式调用 + 重试**（`TokenPlanLlmClient.java:101`）

```java
IOException failure = null;
for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {   // 最多 3 次
    try {
        HttpResponse<String> response = httpClient.send(...);
        if (response.statusCode() != 200) throw toError(response.statusCode(), response.body());
        return toResponse(objectMapper.readTree(response.body()));
    } catch (IOException e) {
        failure = e;
        backoff(attempt, e);          // 300ms * attempt，最后一次不再等待
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new LlmException(ACTION + "请求被中断", e);
    }
}
throw new LlmException(ACTION + describe(failure), failure);
```

只对**连接级 `IOException`** 重试；HTTP 非 200（鉴权失败、限流等）直接抛 `LlmException`，不做无意义重试。

**（5）流式调用 + "首片前重试"**（`TokenPlanLlmClient.java:127`）

```java
AtomicBoolean emitted = new AtomicBoolean();
return Flux.fromStream(lines)
        .mapNotNull(this::toChunk)
        .doOnNext(chunk -> emitted.set(true))
        .onErrorMap(e -> e instanceof LlmException llm ? llm : new LlmException(ACTION + describe(e), e))
        .doFinally(signal -> lines.close())
        // 已经输出过内容后重试会造成重复，所以只在首个分片之前重试
        .onErrorResume(e -> emitted.get() ? Flux.error(e) : retryStream(request, attempt, e));
```

- 用 `BodyHandlers.ofLines()` 拿到 `Stream<String>`，再 `Flux.fromStream` 适配成响应式流；`doFinally` 保证任何终止信号下都关闭底层流。
- **重试安全边界**：只有在还没有任何分片被消费时才重试（`emitted == false`），一旦已经吐过内容就原样报错——否则前端会看到重复内容。
- 流式请求**不设请求级超时**（长回答会被超时切断），由 SSE 的 `agent.timeout` 兜底。
- `retryStream` 用 `Mono.delay(300ms * attempt).thenMany(...)` 做退避，最多 3 次。

**（6）分片解析 `toChunk`**

只处理 `data:` 开头的行，`[DONE]` 与空行返回 `null`（配合 `mapNotNull` 过滤）；解析出 `delta.content`、`delta.reasoning_content`、`delta.tool_calls[{index,id,function{name,arguments}}]` 与 `finish_reason`。

**（7）错误映射 `toError`**

把上游 `{"error":{message,id,type,code}}` 格式化成可读文案：`Token Plan 调用失败：[code] message，requestId=id`，前端直接展示。

### 4.4 ChatChunkCollector —— 流式聚合

`llm/ChatChunkCollector.java`

流式分片里工具调用是**按 index 分片**的（名称一次、参数多次增量），因此聚合器用 `TreeMap<Integer, PartialToolCall>` 按 index 归并：

```java
int index = delta.index() != null ? delta.index() : nextIndex;   // 缺 index 时按出现顺序兜底
nextIndex = Math.max(nextIndex, index + 1);
PartialToolCall call = toolCalls.computeIfAbsent(index, key -> new PartialToolCall());
if (delta.id() != null) call.id = delta.id();
if (delta.name() != null) call.name = delta.name();
if (delta.argumentsDelta() != null) call.arguments.append(delta.argumentsDelta());
```

文本与思考过程各自一个 `StringBuilder`；`toResponse()` 输出与同步接口**完全一致**的 `ChatResponse`，这正是"同步/流式共用一套编排逻辑"的前提。

### 4.5 工具层

`tool/AgentTool.java` 定义四个方法：`name()`、`description()`、`parameters()`（JSON Schema）、`execute(JsonNode)`。

`DefaultToolRegistry`：

- 构造时把 `List<AgentTool>` 收成 `LinkedHashMap<name, tool>`（重名保留第一个）。
- `specs()` 把所有工具转成 `ToolSpec` 交给模型。
- `execute(name, argumentsJson)`：**异常不外抛**，统一转成 `ToolResult(false, "工具执行失败: ...")`；未注册工具返回 `ToolResult(false, "未注册的工具: name")`。这样模型能拿到失败原因并在下一轮自我修正，而不是让整个 Agent 请求失败。

内置工具：

- `CalculatorTool`：手写**递归下降解析器**（`expression → term → factor → number`），支持 `+ - * /`、括号、一元正负号、空白；限制表达式长度 200；除数为 0、括号不匹配、无法解析都抛 `IllegalArgumentException`（由注册表转成失败结果）。不使用 `ScriptEngine` 之类可执行任意代码的方案，避免注入风险。
- `CurrentTimeTool`：按 IANA 时区返回 `yyyy-MM-dd HH:mm:ss (zone)`，默认 `Asia/Shanghai`，非法时区抛异常。

### 4.6 会话存储

`store/InMemoryConversationStore.java`

```java
private static final class Session {
    private final List<ChatMessage> messages = new ArrayList<>();
    private Instant updatedAt = Instant.now();
    private synchronized void append(List<ChatMessage> newMessages) { ... }
    private synchronized List<ChatMessage> snapshot() { return List.copyOf(messages); }
    private synchronized SessionSummary summary(String sessionId) { ... }
}
```

- 外层 `ConcurrentHashMap` 保证不同会话互不干扰；单个会话内部用 `synchronized` 保证消息列表的追加/读取原子性。
- `snapshot()` 返回不可变副本，避免调用方拿到会被并发修改的引用。
- 局限：进程重启即丢失、不支持多实例共享。替换成 Redis/DB 只需实现 `ConversationStore` 接口（`load/append/clear/list`），其余代码不变。

### 4.7 接口层

`api/AgentController.java`

- **SSE 与线程模型**：`stream()` 里 `new SseEmitter(...)` 后立刻返回，真正的执行放在 `agentTaskExecutor` 线程池里，避免占用 Tomcat 请求线程；`send()` 失败抛 `StreamClosedException` 用于中断执行。
- **会话 id**：`sessionId` 为空时服务端生成 UUID 并通过 `DONE` 事件回传，前端据此续接会话。
- **参数校验**：`AgentChatRequest` 用 `@NotNull/@NotBlank/@Size(max=8000)/@Min(1)/@Max(10)`，由 `GlobalExceptionHandler` 转成 400。

`api/GlobalExceptionHandler.java` 的映射策略：

| 异常 | HTTP | 说明 |
| --- | --- | --- |
| `MethodArgumentNotValidException` | 400 | 拼接字段错误信息 |
| `HttpMessageNotReadableException` / `IllegalArgumentException` | 400 | 请求体不合法 |
| `LlmException` | 502 | 模型调用失败（上游问题），`log.warn` |
| 其他 | 500 | 兜底，`log.error` + "服务器内部错误" |

`config/WebConfig` 按 `agent.allowed-origins` 放开 `/api/**` 的 CORS（GET/POST/DELETE/OPTIONS）。

---

## 5. 配置说明

`src/main/resources/application.yml`：

```yaml
server:
  port: 8080
spring:
  profiles:
    active: ${SPRING_PROFILES_ACTIVE:local}

agent:
  max-iterations: 5          # ReAct 循环默认上限
  timeout: 120s              # SSE 超时 & 非流式请求超时
  system-prompt: |           # 系统提示词
    你是一个智能助手。需要实时信息或精确计算时，请调用提供的工具，...
  allowed-origins:
    - http://localhost:5173

llm:
  qwen:                      # DashScope 原生协议，默认关闭（账号欠费时不可用）
    enabled: false
    api-key: ${DASHSCOPE_API_KEY:}
  token-plan:                # OpenAI 兼容协议
    enabled: true
    base-url: https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1
    api-key: ${TOKEN_PLAN_API_KEY:}
    default-model: qwen3.7-plus
    models: []               # 留空 → 从 /models 自动发现对话模型
```

密钥管理：本地开发把 key 写在**已被 gitignore 的** `application-local.yml`；生产用环境变量 `TOKEN_PLAN_API_KEY` 注入，不要提交到仓库。

配置绑定类：`AgentProperties`（`agent.*`）、`TokenPlanProperties`（`llm.token-plan.*`）、`QwenProperties`（`llm.qwen.*`），由启动类的 `@ConfigurationPropertiesScan` 自动注册。

---

## 6. 关键设计决策

| 决策 | 原因 |
| --- | --- |
| 接入层用 `record` + 接口，编排层只认 `LlmClient` | 换供应商不改业务代码；同步/流式返回结构统一 |
| 流式用 `Flux` 适配而非 WebFlux | 只需背压无关的"流 → 事件"转换，保持 Spring MVC 简单性 |
| `ChatChunkCollector` 让流式与同步产出同构 `ChatResponse` | ReAct 循环只写一套 |
| 工具执行异常转成 `ToolResult(false, ...)` 而不是抛异常 | 让模型看到失败原因并自我修正，Agent 请求不中断 |
| 思考过程入库但不回传模型 | 兼容协议对未知字段敏感，避免 400 |
| 流式重试只在首个分片前 | 已输出内容后重试会造成重复文本 |
| 固定 HTTP/1.1 | 规避 HTTP/2 升级被网关重置连接 |
| 连续 3 轮工具失败即熔断 | 防止模型在坏工具上死循环烧 token |
| 轮次用尽后做一次不带工具的收尾调用 | 保证总有可展示的最终答案，同时用 `reachedLimit` 明确告知前端 |

---

## 7. 扩展指南

**新增模型供应商**

1. 在 `llm/Provider` 增加枚举项（含展示名）。
2. 新建 `XxxLlmClient implements LlmClient`，加 `@Component`（建议配 `@ConditionalOnProperty` 开关）。
3. 在 `toBody`/`toResponse`/`toChunk` 里做协议映射；流式必须能产出 `ChatChunk`（含 `reasoningDelta`、`toolCallDeltas`）。
4. `application.yml` 增加 `llm.xxx.*` 配置与 `XxxProperties`。

**新增工具**

1. 实现 `AgentTool`（`name/description/parameters/execute`），加 `@Component`。
2. `parameters()` 用 JSON Schema 描述入参，`execute` 抛异常即视为失败（注册表会转成失败结果）。
3. 无需改注册表或编排层，`DefaultToolRegistry` 自动收集。

**换持久化会话**

实现 `ConversationStore` 的 `load/append/clear/list`，替换 `@Component` 实现即可（注意保留并发安全与"标题取首条用户消息"的语义）。

---

## 8. 测试覆盖

`mvn -o test` 共 18 个用例：

| 测试类 | 数量 | 覆盖点 |
| --- | --- | --- |
| `TokenPlanLlmClientTest` | 7 | 工具调用/用量/思考过程映射、assistant+tool 消息回填、流式分片合并、上游错误格式化、模型发现过滤、**连接重置后重试（同步 + 流式）** |
| `AgentExecutorTest` | 4 | ReAct 循环、轮次上限收尾、思考过程事件与入库 |
| `QwenLlmClientTest` | 3 | 原生协议映射与错误提示 |
| `ChatChunkCollectorTest` | 2 | 分片聚合 |
| `CalculatorToolTest` | 2 | 表达式解析 |

`TokenPlanLlmClientTest` 用 `com.sun.net.httpserver.HttpServer` 起本地桩服务，重试用例里首次请求直接 `exchange.close()` 不返回响应来模拟连接重置。
