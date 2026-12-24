package com.example.aiticketassistant.application.assistant;

import com.example.aiticketassistant.application.agent.AiClientPort;
import com.example.aiticketassistant.application.agent.AiRequest;
import com.example.aiticketassistant.application.agent.IntentAgent;
import com.example.aiticketassistant.application.agent.IntentResult;
import com.example.aiticketassistant.application.agent.KnowledgeAgent;
import com.example.aiticketassistant.application.agent.OrderAgent;
import com.example.aiticketassistant.application.assembler.AssistantResponseAssembler;
import com.example.aiticketassistant.application.memory.ConversationMemoryPort;
import com.example.aiticketassistant.application.memory.ConversationTurn;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.application.tool.ToolDispatcher;
import com.example.aiticketassistant.application.tool.ToolMetadata;
import com.example.aiticketassistant.application.tool.ToolNames;
import com.example.aiticketassistant.application.tool.ToolRegistry;
import com.example.aiticketassistant.application.tool.ToolResult;
import com.example.aiticketassistant.application.workflow.WorkflowContext;
import com.example.aiticketassistant.application.workflow.WorkflowStep;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Service
public class AssistantWorkflowService {
    private static final Logger log = LoggerFactory.getLogger(AssistantWorkflowService.class);
    private static final Pattern ORDER_NO_PATTERN = Pattern.compile("\\bORD-[A-Za-z0-9-]+\\b");
    private static final Pattern PRODUCT_ID_PATTERN = Pattern.compile("\\bCLOTH-[A-Z]+-\\d{3}\\b");
    private static final ConversationMemoryPort NOOP_MEMORY = new ConversationMemoryPort() {
        @Override
        public List<ConversationTurn> recentMessages(String sessionId, int maxMessages) {
            return List.of();
        }

        @Override
        public void appendExchange(String sessionId, ConversationTurn userTurn, ConversationTurn assistantTurn) {}

        @Override
        public void clear(String sessionId) {}
    };

    private final IntentAgent intentAgent;
    private final OrderAgent orderAgent;
    private final KnowledgeAgent knowledgeAgent;
    private final ToolDispatcher toolDispatcher;
    private final ToolRegistry toolRegistry;
    private final AssistantResponseAssembler responseAssembler;
    private final AiClientPort aiClient;
    private final BlockingExecutor blockingExecutor;
    private final ConversationMemoryPort conversationMemory;
    private final int maxHistoryMessages;

    public AssistantWorkflowService(IntentAgent intentAgent, OrderAgent orderAgent, KnowledgeAgent knowledgeAgent,
                                    ToolDispatcher toolDispatcher, ToolRegistry toolRegistry,
                                    AssistantResponseAssembler responseAssembler, AiClientPort aiClient) {
        this(intentAgent, orderAgent, knowledgeAgent, toolDispatcher, toolRegistry, responseAssembler,
                aiClient, new BlockingExecutor(), NOOP_MEMORY, 10);
    }

    @Autowired
    public AssistantWorkflowService(IntentAgent intentAgent, OrderAgent orderAgent, KnowledgeAgent knowledgeAgent,
                                    ToolDispatcher toolDispatcher, ToolRegistry toolRegistry,
                                    AssistantResponseAssembler responseAssembler, AiClientPort aiClient,
                                    BlockingExecutor blockingExecutor,
                                    ConversationMemoryPort conversationMemory,
                                    AssistantProperties properties) {
        this(intentAgent, orderAgent, knowledgeAgent, toolDispatcher, toolRegistry, responseAssembler,
                aiClient, blockingExecutor, conversationMemory,
                Math.max(2, (properties == null ? 5 : properties.redis().sessionMaxTurns()) * 2));
    }

    public AssistantWorkflowService(IntentAgent intentAgent, OrderAgent orderAgent, KnowledgeAgent knowledgeAgent,
                                    ToolDispatcher toolDispatcher, ToolRegistry toolRegistry,
                                    AssistantResponseAssembler responseAssembler, AiClientPort aiClient,
                                    BlockingExecutor blockingExecutor,
                                    ConversationMemoryPort conversationMemory,
                                    int maxHistoryMessages) {
        this.intentAgent = intentAgent;
        this.orderAgent = orderAgent;
        this.knowledgeAgent = knowledgeAgent;
        this.toolDispatcher = toolDispatcher;
        this.toolRegistry = toolRegistry;
        this.responseAssembler = responseAssembler;
        this.aiClient = aiClient;
        this.blockingExecutor = blockingExecutor;
        this.conversationMemory = conversationMemory == null ? NOOP_MEMORY : conversationMemory;
        this.maxHistoryMessages = Math.max(2, maxHistoryMessages);
    }

    public Flux<AssistantEvent> stream(AssistantRequest request) {
        return Flux.defer(() -> {
            WorkflowContext context = new WorkflowContext(request.sessionId(), request.customerId(), request.orderNo(), request.message());
            return loadConversationHistory(context)
                    .flatMapMany(history -> runWorkflow(context))
                    .onErrorResume(ex -> {
                        log.error("Assistant workflow failed for session={} trace={}: {}",
                                context.sessionId(), context.trace().traceId(), ex.getMessage(), ex);
                        String safeMessage = (ex.getMessage() == null || ex.getMessage().isBlank())
                                ? "系统处理请求时发生异常，请稍后重试"
                                : ex.getMessage();
                        return Flux.just(AssistantEvent.of(
                                AssistantEventType.ERROR,
                                safeMessage,
                                Map.of("error", ex.getClass().getSimpleName(), "traceId", context.trace().traceId())));
                    });
        });
    }

    private Mono<List<ConversationTurn>> loadConversationHistory(WorkflowContext context) {
        return blockingExecutor.execute(() -> {
            List<ConversationTurn> history = conversationMemory.recentMessages(context.sessionId(), maxHistoryMessages);
            context.conversationHistory(history);
            return history;
        });
    }

    private Flux<AssistantEvent> runWorkflow(WorkflowContext context) {
        if (!shouldUseAgentWorkflow(context.userMessage())) {
            return runDirectQwen(context);
        }
        return Flux.concat(
                Flux.just(
                        AssistantEvent.of(AssistantEventType.WORKFLOW_STARTED, "Workflow started", Map.of(
                                "traceId", context.trace().traceId(),
                                "sessionId", context.sessionId(),
                                "historyTurns", context.conversationHistory().size() / 2)),
                        AssistantEvent.of(AssistantEventType.AGENT_STARTED, "Intent Agent 正在识别意图", Map.of("agent", "IntentAgent"))),
                runIntentAgent(context).flatMapMany(intent -> Flux.concat(
                        runTools(context, intent),
                        Flux.defer(() -> runContextAgentsAndFinalAnswer(context)))));
    }

    private Mono<IntentResult> runIntentAgent(WorkflowContext context) {
        return blockingExecutor.execute(() -> {
            WorkflowStep intentStep = context.trace().startStep("IntentAgent", "agent", Map.of("message", context.userMessage()));
            IntentResult intent = intentAgent.analyze(context, toolMetadataJson());
            context.intent(intent);
            context.trace().complete(intentStep, Map.of("intent", intent.intent().name(), "confidence", intent.confidence()));
            return intent;
        });
    }

    private Flux<AssistantEvent> runTools(WorkflowContext context, IntentResult intent) {
        List<AssistantEvent> events = new ArrayList<>();
        events.add(AssistantEvent.of(AssistantEventType.AGENT_COMPLETED, "Intent Agent 已完成", Map.of(
                "agent", "IntentAgent",
                "intent", intent.intent().name(),
                "title", intent.title(),
                "priority", intent.priority().name(),
                "confidence", intent.confidence())));
        if (intent.toolCalls().isEmpty()) {
            return Flux.fromIterable(events);
        }
        events.add(AssistantEvent.of(AssistantEventType.TOOL_CALL, "AI requested tool calls", Map.of("toolCalls", intent.toolCalls())));
        events.add(AssistantEvent.of(AssistantEventType.AGENT_STARTED, "ToolDispatcher 正在执行工具", Map.of("toolCount", intent.toolCalls().size())));
        return Flux.concat(
                Flux.fromIterable(events),
                blockingExecutor.execute(() -> {
                            WorkflowStep toolStep = context.trace().startStep("ToolDispatcher", "tool", Map.of("count", intent.toolCalls().size()));
                            List<ToolResult> results = toolDispatcher.dispatchAll(intent.toolCalls(), context);
                            context.trace().complete(toolStep, Map.of("results", results));
                            return results;
                        })
                        .flatMapMany(results -> Flux.fromIterable(toolEvents(results))));
    }

    private Flux<AssistantEvent> runContextAgentsAndFinalAnswer(WorkflowContext context) {
        boolean needsOrderAnalysis = hasSuccessfulToolResult(context, ToolNames.QUERY_ORDER);
        boolean needsKnowledgeAnswer = hasSuccessfulToolResult(context, ToolNames.SEARCH_KNOWLEDGE);
        return Flux.concat(
                contextAgentStartedEvents(needsOrderAnalysis, needsKnowledgeAnswer),
                Mono.zip(runOrderAgent(context, needsOrderAnalysis), runKnowledgeAgent(context, needsKnowledgeAnswer))
                        .flatMapMany(tuple -> {
                            String orderAnalysis = tuple.getT1();
                            String knowledgeAnswer = tuple.getT2();
                            String finalText = responseAssembler.assemble(context, orderAnalysis, knowledgeAnswer);
                            return recordConversationExchange(context, finalText)
                                    .thenMany(Flux.concat(
                                            contextEvents(context, needsOrderAnalysis, needsKnowledgeAnswer, orderAnalysis, knowledgeAnswer),
                                            streamText(finalText),
                                            Flux.just(AssistantEvent.of(AssistantEventType.TRACE, "Workflow trace", Map.of(
                                                    "traceId", context.trace().traceId(),
                                                    "steps", context.trace().steps())))));
                        }));
    }

    private Mono<Void> recordConversationExchange(WorkflowContext context, String finalAnswer) {
        return blockingExecutor.execute(() -> {
            String userProduct = extractFirstMatch(PRODUCT_ID_PATTERN, context.userMessage());
            String assistantProduct = resolveReferencedProduct(context, finalAnswer, userProduct);
            String userOrder = context.orderNo() != null && !context.orderNo().isBlank()
                    ? context.orderNo()
                    : extractFirstMatch(ORDER_NO_PATTERN, context.userMessage());
            String assistantOrder = userOrder != null ? userOrder : extractFirstMatch(ORDER_NO_PATTERN, finalAnswer);
            String intentName = context.intent() == null ? "DIRECT_QA" : context.intent().intent().name();

            conversationMemory.appendExchange(
                    context.sessionId(),
                    ConversationTurn.user(context.userMessage(), userProduct, userOrder),
                    ConversationTurn.assistant(finalAnswer, intentName, assistantProduct, assistantOrder));
            return null;
        }).then();
    }

    private String resolveReferencedProduct(WorkflowContext context, String finalAnswer, String fallbackProduct) {
        for (ToolResult result : context.toolResults()) {
            if (result.success() && ToolNames.CREATE_ORDER.equals(result.tool()) && result.data() instanceof Map<?, ?> data) {
                Object pid = data.get("productId");
                if (pid != null && !String.valueOf(pid).isBlank()) {
                    return String.valueOf(pid);
                }
            }
        }
        String fromAnswer = extractFirstMatch(PRODUCT_ID_PATTERN, finalAnswer);
        if (fromAnswer != null) {
            return fromAnswer;
        }
        if (!context.knowledgeResults().isEmpty()) {
            String fromTopChunk = extractFirstMatch(PRODUCT_ID_PATTERN, context.knowledgeResults().get(0).chunk().content());
            if (fromTopChunk != null) {
                return fromTopChunk;
            }
        }
        return fallbackProduct != null ? fallbackProduct : context.mostRecentReferencedProductId();
    }

    private String extractFirstMatch(Pattern pattern, String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    private Flux<AssistantEvent> contextAgentStartedEvents(boolean needsOrderAnalysis, boolean needsKnowledgeAnswer) {
        List<AssistantEvent> events = new ArrayList<>();
        if (needsOrderAnalysis || needsKnowledgeAnswer) {
            List<String> agents = new ArrayList<>();
            if (needsOrderAnalysis) {
                agents.add("OrderAgent");
                events.add(AssistantEvent.of(AssistantEventType.AGENT_STARTED, "Order Agent 正在分析订单上下文", Map.of("agent", "OrderAgent")));
            }
            if (needsKnowledgeAnswer) {
                agents.add("KnowledgeAgent");
                events.add(AssistantEvent.of(AssistantEventType.AGENT_STARTED, "Knowledge Agent 正在检索并生成回答", Map.of("agent", "KnowledgeAgent")));
            }
            String headline = (needsOrderAnalysis && needsKnowledgeAnswer) ? "上下文 Agent 正在并行分析" : "上下文 Agent 正在分析";
            events.add(0, AssistantEvent.of(AssistantEventType.AGENT_STARTED, headline, Map.of("agents", agents)));
        }
        return Flux.fromIterable(events);
    }

    private Flux<AssistantEvent> contextEvents(WorkflowContext context, boolean needsOrderAnalysis, boolean needsKnowledgeAnswer,
                                                String orderAnalysis, String knowledgeAnswer) {
        List<AssistantEvent> events = new ArrayList<>();
        if (needsOrderAnalysis || needsKnowledgeAnswer) {
            events.add(AssistantEvent.of(AssistantEventType.AGENT_COMPLETED, "上下文 Agent 已完成", Map.of(
                    "orderAnalysis", orderAnalysis == null ? "" : orderAnalysis,
                    "knowledgeAnswer", knowledgeAnswer == null ? "" : knowledgeAnswer)));
        }
        if (!context.knowledgeResults().isEmpty()) {
            events.add(AssistantEvent.of(AssistantEventType.KNOWLEDGE_SOURCES, "RAG sources retrieved", Map.of("sources", context.knowledgeResults())));
        }
        return Flux.fromIterable(events);
    }

    private Mono<String> runOrderAgent(WorkflowContext context, boolean enabled) {
        if (!enabled) {
            return Mono.just("");
        }
        return blockingExecutor.execute(() -> {
            WorkflowStep orderStep = context.trace().startStep("OrderAgent", "agent", Map.of("tool", ToolNames.QUERY_ORDER));
            String orderAnalysis = orderAgent.analyze(context);
            context.trace().complete(orderStep, Map.of("summary", orderAnalysis));
            return orderAnalysis == null ? "" : orderAnalysis;
        });
    }

    private Mono<String> runKnowledgeAgent(WorkflowContext context, boolean enabled) {
        if (!enabled) {
            return Mono.just("");
        }
        return blockingExecutor.execute(() -> {
            WorkflowStep knowledgeStep = context.trace().startStep("KnowledgeAgent", "agent", Map.of("tool", ToolNames.SEARCH_KNOWLEDGE));
            String knowledgeAnswer = knowledgeAgent.synthesize(context);
            context.trace().complete(knowledgeStep, Map.of("summary", knowledgeAnswer));
            return knowledgeAnswer == null ? "" : knowledgeAnswer;
        });
    }

    private List<AssistantEvent> toolEvents(List<ToolResult> results) {
        List<AssistantEvent> events = new ArrayList<>();
        events.add(AssistantEvent.of(AssistantEventType.TOOL_RESULT, "ToolDispatcher 已执行工具", Map.of("results", results)));
        results.stream()
                .filter(result -> result.success() && "CREATE_TICKET".equals(result.tool()))
                .findFirst()
                .ifPresent(result -> events.add(AssistantEvent.of(AssistantEventType.TICKET_CREATED, "Ticket created", Map.of("ticket", result.data()))));
        results.stream()
                .filter(result -> result.success() && "UPDATE_TICKET".equals(result.tool()))
                .findFirst()
                .ifPresent(result -> events.add(AssistantEvent.of(AssistantEventType.TICKET_UPDATED, "Ticket updated", Map.of("ticket", result.data()))));
        results.stream()
                .filter(result -> result.success() && ToolNames.CREATE_ORDER.equals(result.tool()))
                .findFirst()
                .ifPresent(result -> events.add(AssistantEvent.of(AssistantEventType.ORDER_CONFIRMATION_REQUIRED, "Order confirmation required", Map.of("confirmation", result.data()))));
        return events;
    }

    private boolean hasSuccessfulToolResult(WorkflowContext context, String toolName) {
        return context.toolResults().stream()
                .anyMatch(result -> result.success() && toolName.equals(result.tool()));
    }

    private Flux<AssistantEvent> runDirectQwen(WorkflowContext context) {
        String history = context.recentHistoryPrompt();
        String userPrompt = history.isBlank()
                ? "User message: %s".formatted(context.userMessage())
                : "User message: %s\nRecent conversation history:\n%s".formatted(context.userMessage(), history);
        return blockingExecutor.execute(() -> aiClient.complete(new AiRequest(
                        "DirectQwen",
                        """
                                你是电商客服助手。直接回答普通问答、预算计算、简单商品推理和通用售后知识。
                                如果存在多轮对话历史（Recent conversation history），请结合上下文理解用户的代词指代（如“它”、“这件”）。
                                不要声称已经查询用户订单、账户、地址、支付方式，也不要声称已经下单、改购物车、退款、取消订单或创建工单。
                                如果用户要求真实业务动作或查询个人数据，请提示需要进入业务流程。
                                """,
                        userPrompt,
                        Map.of("customerId", context.customerId(), "orderNo", context.orderNo() == null ? "" : context.orderNo()),
                        false))
                .text())
                .flatMapMany(answer -> recordConversationExchange(context, answer).thenMany(streamText(answer)));
    }

    private boolean shouldUseAgentWorkflow(String message) {
        String value = message == null ? "" : message;
        return ORDER_NO_PATTERN.matcher(value).find()
                || isCatalogFactQuestion(value)
                || isPurchaseAction(value)
                || containsAny(value, "加入购物车", "加购物车", "放购物车", "移除购物车", "删除购物车", "清空购物车")
                || containsAny(value, "我的订单", "查我的订单", "查询我的订单", "帮我查订单", "帮我查一下我的订单", "我有几个订单", "全部订单", "所有订单")
                || containsAny(value, "我的账户", "我的地址", "收货地址", "支付方式", "余额", "积分", "个人信息")
                || containsAny(value, "取消订单", "确认收货", "申请退款", "帮我退款", "修改地址")
                || containsAny(value, "创建工单", "提交工单", "帮我开工单", "更新工单", "关闭工单", "升级工单", "我要投诉");
    }

    private boolean isCatalogFactQuestion(String value) {
        return containsAny(value,
                "商品目录", "服装目录", "商品编号", "编号", "价格", "多少钱", "多少元", "刚好",
                "便宜", "最便宜", "最贵", "更便宜", "低于", "小于", "少于", "以内", "不超过", "预算", "预算有限", "哪几种", "哪些", "有什么")
                && containsAny(value, "衣服", "服装", "商品", "T恤", "衬衫", "牛仔裤", "卫衣", "连衣裙", "夹克", "半身裙", "Polo", "毛衣", "大衣");
    }

    private boolean isPurchaseAction(String value) {
        return !isBudgetQuestion(value)
                && containsAny(value,
                "买一件", "买一条", "买一个", "买一套", "买两件", "买2件", "买3件",
                "买这件", "买那件", "买这款", "买它", "就买它", "就买这件",
                "我要买", "我想买", "想买", "要买", "帮我买", "给我买",
                "购买", "立即购买", "下单", "帮我下单", "我要下单", "创建订单", "确认下单",
                "来一件", "来一条", "来一个", "来一套", "入手", "拿一件", "拿一条", "拿一个");
    }

    private boolean isBudgetQuestion(String value) {
        return containsAny(value, "最多", "几件", "多少件", "买几件", "能买几件", "可以买几件", "预算", "搭配", "推荐", "建议", "比较", "怎么选");
    }

    private boolean containsAny(String value, String... keywords) {
        for (String keyword : keywords) {
            if (value.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private Flux<AssistantEvent> streamText(String text) {
        List<String> chunks = Arrays.stream(text.split("(?<=。|\n)"))
                .filter(chunk -> !chunk.isEmpty())
                .toList();
        if (chunks.isEmpty()) {
            return Flux.just(AssistantEvent.of(AssistantEventType.FINAL, text, Map.of("delta", text, "done", true)));
        }
        StringBuilder full = new StringBuilder();
        return Flux.fromIterable(chunks)
                .delayElements(Duration.ofMillis(90))
                .map(chunk -> {
                    full.append(chunk);
                    return AssistantEvent.of(AssistantEventType.FINAL, chunk, Map.of("delta", chunk, "done", false));
                })
                .concatWith(Mono.fromSupplier(() -> AssistantEvent.of(AssistantEventType.FINAL, full.toString(), Map.of("fullText", full.toString(), "done", true))));
    }

    private String toolMetadataJson() {
        return toolRegistry.metadata().stream()
                .map(this::formatTool)
                .collect(Collectors.joining("\n"));
    }

    private String formatTool(ToolMetadata metadata) {
        return "- %s: %s input=%s result=%s".formatted(metadata.name(), metadata.description(), metadata.inputSchema(), metadata.resultSchema());
    }
}
