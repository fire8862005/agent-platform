package quick.start.boot.agentplatform.mcp.client;

import org.mockito.Mockito;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** 测试模型遵守 Spring AI 2.x 的非空 options 契约，调用结果仍由各测试定义。 */
public final class TestChatModels {

    private TestChatModels() {
    }

    public static ChatModel create() {
        return Mockito.mock(ChatModel.class, invocation -> {
            if (invocation.getMethod().getName().equals("getOptions")) {
                return ToolCallingChatOptions.builder().build();
            }
            return Mockito.RETURNS_DEFAULTS.answer(invocation);
        });
    }

}
