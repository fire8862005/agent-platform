---
title: "02 · HTTP 与 SSE"
description: "同步响应、流式事件、错误脱敏与公开投影。"
weight: 20
---

本指南依据 `agent-platform-web` 与 `agent-platform-app` 中的真实 Controller 和 Mapper，说明如何将 Agent 安全暴露为 HTTP JSON 与 `text/event-stream`（SSE）接口。

## 1. Maven 依赖与真实配置项

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-web</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-webmvc</artifactId>
</dependency>
~~~

`AgentSseProperties`（[AgentSseProperties.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/config/AgentSseProperties.java)）真实配置项：

~~~yaml
agent:
  sse:
    heartbeat-interval: 2s   # 默认 2s；设为 0s 禁用心跳，负值启动失败
~~~

## 2. 端到端接线（仓库真实实现）

### 步骤 1：同步 JSON + 默认 SSE 协议（见 [AgentChatController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentChatController.java)）

`AgentSseSupport` 由 `AgentSseAutoConfiguration` 自动装配。Controller 不直接返回 `AgentClient.Answer`，而是用 `AgentPublicAnswer.from(...)` 与 `sse.adapt(...)` 做白名单投影：

~~~java
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.web.AgentPublicAnswer;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping(AgentApiPaths.BASE)
public class AgentChatController {

    private final AgentClient agent;

    private final AgentSseSupport sse;

    public AgentChatController(AgentClient agent, AgentSseSupport sse) {
        this.agent = agent;
        this.sse = sse;
    }

    @PostMapping
    public AgentPublicAnswer answer(@RequestBody Question question) {
        return AgentPublicAnswer.from(agent.answer(AgentRequest.of(question.message())));
    }

    @PostMapping(value = AgentApiPaths.STREAM, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody Question question) {
        return sse.adapt(agent.answerStream(AgentRequest.of(question.message())));
    }

    public record Question(String message) {
    }

}
~~~

只想换 `complete` 的业务 DTO 时，使用 `sse.adaptAnswer(events, this::publicReply)`，其余事件仍走默认协议。它不审核或隐藏 `delta`；像[设备报修](/docs/samples/repair-assistant/)这样不能提前展示原文的场景，要在传入前过滤增量。

默认协议由 `DefaultAgentSseEventMapper` 提供，事件名和提示常量集中在 `AgentSseEventNames` / `AgentSseMessages`：
- `AgentStreamEvent.Start` → `start`
- `AgentStreamEvent.Delta` → `delta`（携带 `AgentContentFormat`，默认 `PLAIN_TEXT`）
- `AgentStreamEvent.InteractionRequested` → `interaction`
- `AgentStreamEvent.Complete` → `complete`（仅公开 `answer` 与 `executionId`，不含原始 evidence）
- 上游异常 → `error`（随后正常结束流，不追加 `complete`）
- 心跳 → `:keep-alive`（纯 SSE 注释帧）

### 步骤 2：注册统一 HTTP 异常处理器（见 [ApiExceptionHandler.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/ApiExceptionHandler.java)）

继承框架提供的 `AgentHttpExceptionHandler` 并声明为 `@RestControllerAdvice`，将 `AgentRequestValidationException`、`AgentNotFoundException`、`AgentExecutionException` 等统一映射为脱敏响应。

### 步骤 3（可选）：自定义业务 SSE 协议（见 [DemoSseEventMapper.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java)）

实现 `AgentSseEventMapper<T>` 即可定制事件名与 payload DTO，同时继续复用框架的心跳、单次订阅和取消传播：

~~~java
// 真实示例：DemoSseEventMapper 将 Start/Delta/InteractionRequested/Complete 映射为
// ready / content / interaction / finished，异常映射为 problem
return sse.adapt(agent.answerStream(AgentRequest.of(question.message())), demoSseEventMapper);
~~~

如需适配任意原生 `Flux<T>`（例如 `chatResponseStream`），使用三参重载 `sse.adapt(flux, itemMapper, errorMapper)`（参考 [GovernanceExamplesController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/GovernanceExamplesController.java)）。

## 3. 安全与边界清单

- `AgentSseSupport` 的心跳不刷新模型空闲超时，也不延长总执行期限。
- 参数校验失败会在流建立前同步抛 `AgentRequestValidationException`，走 HTTP 400 而非 SSE `error`。
- 自定义 `AgentSseEventMapper.mapError` 严禁直接把 `Throwable.getMessage()`、cause 链或工具原始结果序列化给前端。

## 4. 当前代码能力边界与不足

- **不包含认证、CORS/CSRF 或接口限流**：`agent-platform-web` 故意不引入 `spring-boot-starter-security` 和 Web 服务器 starter；认证、会话安全与防刷限流必须由业务应用自行配置（可参考 [MdsWeb.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsWeb.java#L392-L452)）。
- **无内置 Markdown 消毒器**：框架只透传 `AgentContentFormat`（`PLAIN_TEXT` / `MARKDOWN`），不负责 HTML/Markdown XSS 过滤。
- **不提供普通聊天流断线重传**：`AgentSseSupport` 只订阅传入的上游流并映射事件，不主动启动 Agent、重试或缓存 delta。重复订阅 `answerStream` 这类冷流会产生新的执行；`streamExecution().events()` 的同一句柄只允许一次订阅，重复订阅会拒绝。需要可恢复事件回放请结合 [场景 07](/docs/scenarios/07-task-state-approval-recovery/) 的 `TaskRunSseSupport`，回放业务事件不等于重放模型 delta。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 02`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-web -am test
mvn -B -ntp -pl agent-platform-app -am -Dtest=AgentFlowTest "-Dsurefire.failIfNoSpecifiedTests=false" test
~~~

- 参考实现：[AgentSseSupport.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-web/src/main/java/quick/start/boot/agentplatform/web/AgentSseSupport.java)、[AgentChatController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentChatController.java)、[DemoSseEventMapper.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoSseEventMapper.java)
