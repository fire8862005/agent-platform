---
title: "04 · 多轮与历史"
description: "记忆窗口、持久化历史与主体隔离。"
weight: 40
---

本指南依据 `AgentConversations`、`samples/context-rag` 的 `PersistentConversation` 以及 `samples/mds-assistant` 的 `JdbcMdsConversationStore`，说明平台当前支持的两条多轮会话接入路线及其能力边界。

## 1. 两条路线对比

| 维度 | 路线 A：框架 `AgentConversations` + `ChatMemory` | 路线 B：应用自建 JDBC 会话库 + Revision CAS |
| --- | --- | --- |
| 框架直接提供 | `AgentConversations`（键派生 `ac1_*` + 自动挂载 `MessageChatMemoryAdvisor`） | 仅提供公共摘要工具 `StructuredDigests` 与 `ContextBudgetAdvisor` |
| 当前会话历史 / 清空会话 | `AgentConversations.history(key)` / `clear(key)`；不提供跨会话列表和保留策略 | 应用在业务库中实现（参考 `JdbcMdsConversationStore`） |
| 并发写入保护 | 依赖外部 `ChatMemory` 实现 | 显式 `revision` / `generation` CAS，冲突抛 `ConcurrentModificationException` |
| 仓库真实参考 | [AgentConversations.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentConversations.java) | [PersistentConversation.java](https://github.com/fire8862005/agent-platform/blob/main/samples/context-rag/src/main/java/quick/start/boot/agentplatform/sample/context/PersistentConversation.java)、[JdbcMdsConversationStore.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/JdbcMdsConversationStore.java) |

## 2. 路线 A：使用 `AgentConversations` 快速接入轻量记忆

`AgentConversations` 内部通过 `StructuredDigests.sha256Bytes(namespace, tenant, subject, conversationId)` 派生 36 字符内的隔离键 `ac1_*`，并自动配置 `MessageChatMemoryAdvisor`：

~~~java
import java.util.Map;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.springai.AgentConversations;

@Configuration
public class SupportConversationConfiguration {

    @Bean
    AgentConversations supportConversations() {
        var memory = MessageWindowChatMemory.builder().maxMessages(20).build();
        return new AgentConversations("support", memory);
    }

}

// 服务端认证并确认主体对 conversationId 的访问权限后构造 Key：
var key = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = supportConversations.request(key, message, Map.of("toolGroup", "readonly"));
var answer = agentClient.answer(request);

// 调试或“重新开始”前先确认会话归属，再读取或清空当前会话
var recentMessages = supportConversations.history(key);
supportConversations.clear(key);
~~~

> 注意：不要在 `ChatClient` 上重复安装 `MessageChatMemoryAdvisor`。

## 3. 路线 B：持久化会话与并发 CAS

新业务可以通过可选的 `agent-platform-conversation` 模块接入会话历史、近期窗口及版本提交。下面两个样例也展示了使用原生记忆存储或业务专用表时的接线方式。[持久会话开发指南](/docs/concepts/conversations/)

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

对话记忆继续由 `ChatMemory` 保存；可另外为最终模型输入配置预算 Advisor，超限时丢弃较早的完整用户轮次。下面保留最近 6 轮（包含当前轮）：

~~~java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import quick.start.boot.agentplatform.springai.context.AgentContextSupport;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.RecentTurnsContextOverflowReducer;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;

var budget = ContextBudgetAdvisor.withOverflowReducer(
        new ContextBudget(8192, 512, 512),
        new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()),
        new RecentTurnsContextOverflowReducer(6));

var client = AgentContextSupport.configure(
        ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(512)),
        budget).build();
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
