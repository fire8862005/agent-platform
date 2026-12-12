---
title: "04 · 多轮与历史"
description: "记忆窗口、持久化历史与主体隔离。"
weight: 40
---

本指南说明轻量记忆、可选持久会话模块和应用自建会话库三条路线。先判断是否需要历史分页、完整轮次提交和业务专用保留策略，再选择存储方式。短期记忆、长期记忆、Token 预算与摘要的详细原理见[上下文管理、记忆与预算](/docs/concepts/context-management/)。

## 1. 三条路线对比

| 维度 | 路线 A：轻量记忆 | 路线 B：可选持久会话模块 | 路线 C：应用专用会话库 |
| --- | --- | --- | --- |
| 入口 | `AgentConversations` + 应用提供的 `ChatMemory` | `ConversationSupport` + `ConversationHistoryStore` | 应用自行实现存储和提交策略 |
| 适合需求 | 当前会话追问与有限记忆窗口 | 完整问答、历史分页、近期窗口和版本提交 | 业务专用目录、保留期及存储模型 |
| 并发保护 | 依赖应用提供的 `ChatMemory` 实现 | `JdbcConversationHistoryStore` 提供代次/版本 CAS | 应用负责，参考样例的 revision/generation CAS |
| 历史与删除 | `history(key)` / `clear(key)` 操作当前记忆 | 单会话历史分页、轮次查询和按代次删除 | 按业务表和归属策略实现 |
| 真实参考 | `AgentConversations`、客服轻量会话 | [持久会话开发指南](/docs/concepts/conversations/)、客服持久多轮 | Context RAG 的 `PersistentConversation`、MDS 的 `JdbcMdsConversationStore` |

三条路线都需要应用执行身份认证和会话归属校验。会话目录、批量删除和滚动保留策略由应用管理；框架的存储键隔离不能替代鉴权。

## 2. 路线 A：使用 `AgentConversations` 快速接入轻量记忆

`AgentConversations` 内部通过 `StructuredDigests.sha256Bytes(namespace, tenant, subject, conversationId)` 派生 36 字符内的隔离键 `ac1_*`。构建 `AgentClient` 时调用 `.apply(conversations.memory())` 挂载唯一 `MessageChatMemoryAdvisor`，每轮用同一对象的 `request(...)` 或 `requestBuilder(...)` 发起调用；框架会校验 Client 与请求绑定同一实例并防止动态篡改会话键：

~~~java
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentConversations;

@Configuration
public class SupportConversationConfiguration {

    @Bean
    AgentConversations supportConversations() {
        var memory = MessageWindowChatMemory.builder().maxMessages(20).build();
        return new AgentConversations("support", memory);
    }

    @Bean
    AgentClient supportAgent(AgentClientFactory factory, ChatClient.Builder builder,
            AgentConversations conversations) {
        return factory.builder("support", builder)
            .system("你是客服助手")
            .apply(conversations.memory())
            .build();
    }

}

// 服务端认证并确认主体对 conversationId 的访问权限后构造 Key：
var key = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = supportConversations.request(key, message, Map.of("toolGroup", "readonly"));
var answer = supportAgent.answer(request);

// 调试或“重新开始”前先确认会话归属，再读取或清空当前会话
var recentMessages = supportConversations.history(key);
supportConversations.clear(key);
~~~

> 注意：多个助手需要共享同一轻量记忆时，显式 `.apply(同一个 conversations.memory())`；不可再叠加其他 `MemoryAdvisor`，也不能在 `configure`/`prepare` 中覆写 `ChatMemory.CONVERSATION_ID`。原生 `MessageChatMemoryAdvisor` 在模型调用前就会写入用户消息，若模型失败可能留下半轮记录；需要“仅认可完整问答才落库”请改用路线 B。

## 3. 路线 B：可选持久会话模块与版本提交

需要完整问答提交和单会话历史分页时，优先评估 `agent-platform-conversation`：`ConversationHistoryStore` 定义历史和版本契约，`JdbcConversationHistoryStore` 提供 JDBC 实现。先创建作用域 `var conversations = ConversationSupport.scoped(store, namespace, recentTurns)`，构建期通过 `.apply(conversations.history())` 挂载自动历史，每轮通过 `conversations.request(key, turnId, question)`（或 `requestBuilder`）构造标准四字段请求；由执行器在受管终结阶段完成提交后再交付 `Complete`。同步模型调用在数据库事务外执行；多调用或非 `Answer` 编排继续使用 `new ConversationSupport(history, recentTurns).execute(...)`。完整 Bean 和服务层接线见[持久会话开发指南](/docs/concepts/conversations/)。

例如 `ConversationSupport.scoped(history, "support", 10)` 最多加载 10 个已提交轮次。最终 Prompt 还要计入当前问题、检索和工具消息；是否再裁剪由预算配置决定。加载窗口、输入裁剪和历史保留是三个独立决策。同一逻辑会话可路由到不同模型、不同窗口的 `AgentClient`，只需各自用相同存储和 `namespace` 创建 `Scoped` 并由可信路由表限定候选目标。

自动历史和 `ConversationSupport.execute` 都会在调用模型或业务回调前，按当前会话代次和 `turnId` 拒绝已提交轮次，即使它已不在最近几轮中。并发首次请求可能同时通过预检，最终仍靠 `append` 的版本检查决定谁能提交。这不能替代有副作用工具的业务幂等。

### 路线 C：应用专用会话库

当存储模型和保留策略需要业务自定义时，可参考下面两份样例。它们是应用层实现，不是接入通用模块必须复制的代码。

仓库中已有两份经过验证的应用层持久化样例：

1. **基于 Spring AI `ChatMemoryRepository` + 版本表** — [PersistentConversation.java](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PersistentConversation.java)：
   - `load(id)` 先读取 `SAMPLE_CONVERSATION` 的 `revision` 与历史消息；
   - 模型调用**在数据库事务之外**执行，避免长耗时 I/O 占用数据库连接；
   - 校验回复非空、无未完工具调用且 `finishReason != "length"` 后，在事务内执行 `UPDATE SAMPLE_CONVERSATION SET revision = revision + 1 WHERE id = ? AND revision = ?` 并调用 `memory.saveAll(id, retained)`。
2. **基于独立问答轮次表（支持会话列表、删除、90 天滚动保留、最近 10 轮追问）** — [JdbcMdsConversationStore.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/JdbcMdsConversationStore.java)：
   - `Owner.storageId()` 复用 `StructuredDigests.sha256Hex(issuer, subject)` 隔离不同 OIDC 主体；
   - `open(owner, conversationId)` 返回 `(generation, revision, 最近 10 轮 turns)`；
   - `find(owner, conversationId)` 与 `list(owner)` 仅执行带 `expires_at > ?` 的纯只读查询，过期清理由 `ConversationRetentionJob` 定时执行 `purgeExpired()`；
   - `append(owner, conversationId, generation, expectedRevision, question, answer)` 仅在查询成功后通过 `generation + revision` CAS 提交完整问答轮次，冲突抛 `ConcurrentModificationException`。

## 4. 安全与边界清单

- `AgentConversations.Key` 只负责存储键隔离，**不能替代**认证和会话归属鉴权。
- 聊天正文与调用审计应分开存储；审计库不保存问题正文、模型输出和业务数据行。
- 历史轮次只用于追问语义解析，实时业务事实每轮仍须经业务接口按当前权限重新获取。

### 超预算时确定性裁剪旧轮次

以下保留最小接线。预算公式、可省略段、裁剪顺序、摘要与长期记忆的完整说明见[上下文管理、记忆与预算](/docs/concepts/context-management/)。

对话记忆继续由 `ChatMemory` 保存；可另外为最终模型输入配置预算 Advisor，超限时丢弃较早的完整用户轮次。下面保留最近 6 轮（包含当前轮）：

~~~java
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.RecentTurnsContextOverflowReducer;

var budget = ContextBudgetAdvisor.textTokens(8192, 512, 512)
    .withOverflowReducer(new RecentTurnsContextOverflowReducer(6));

var agent = factory.builder("chat", model)
    .options(ToolCallingChatOptions.builder().maxTokens(512))
    .context(budget)
    .build();
~~~

裁剪器保留系统消息，并按完整用户轮次保留其中的助手消息、工具调用和工具响应；它不做模型摘要，也不修改持久化历史。裁剪后仍超出预算时，Advisor 会拒绝调用模型，而不是继续删减必需上下文。文本 Token 估算不能代替多模态模型专用估算器。

## 5. 当前代码能力边界与不足

- **历史保留和会话目录由应用管理。** 可选持久会话模块提供单会话历史分页、近期窗口、版本提交及按代次删除。会话目录、批量删除和滚动保留规则可参考 MDS 样例。`AgentConversations` 的 `history(key)` / `clear(key)` 操作对应应用提供的 `ChatMemory`。
- **跨进程实时会话同步需应用自建**：`MessageWindowChatMemory` 默认为内存存储，多实例部署必须为 `ChatMemory` 显式配置持久化的 `ChatMemoryRepository` 或采用路线 B。

## 6. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 04`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-app -am -Dtest=SupportConversationHttpExampleTest "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -B -ntp -pl samples/context-rag -am -Dtest=PersistentConversationTest "-Dsurefire.failIfNoSpecifiedTests=false" test
mvn -B -ntp -pl samples/mds-assistant -am -Dtest=JdbcMdsConversationStoreTest,MdsConversationWebTest "-Dsurefire.failIfNoSpecifiedTests=false" test
~~~

- 参考实现：[AgentConversations.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentConversations.java)、[PersistentConversation.java](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PersistentConversation.java)、[JdbcMdsConversationStore.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/JdbcMdsConversationStore.java)
