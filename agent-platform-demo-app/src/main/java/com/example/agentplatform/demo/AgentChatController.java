package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.core.ToolInvocationContext;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/agent")
public class AgentChatController {

    private final AgentChatService agent;

    public AgentChatController(AgentChatService agent) {
        this.agent = agent;
    }

    @PostMapping
    public AgentChatService.Answer answer(@RequestBody Question question) {
        // 学习应用的服务端演示身份；正式接入时从认证主体取得，不能从模型或请求体认领。
        return agent.answer(question.message(),
                new ToolInvocationContext("demo-user", "demo-tenant", false, java.util.Set.of("CUSTOMER_READ")));
    }

    public record Question(String message) {
    }

}
