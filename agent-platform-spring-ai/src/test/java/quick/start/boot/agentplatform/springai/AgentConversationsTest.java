package quick.start.boot.agentplatform.springai;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentConversationsTest {

    @Test
    void readsAndClearsHistoryUsingTheSameIsolatedStorageKey() {
        var memory = mock(ChatMemory.class);
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("tenant-a", "user-a", "conversation-a");
        var request = conversations.request(key, "hello");
        List<Message> history = List.of(new UserMessage("previous question"));
        when(memory.get(request.memoryConversationId())).thenReturn(history);

        var loaded = conversations.history(key);
        assertThat(loaded).containsExactlyElementsOf(history);
        assertThatThrownBy(loaded::clear).isInstanceOf(UnsupportedOperationException.class);
        conversations.clear(key);

        verify(memory).get(request.memoryConversationId());
        verify(memory).clear(request.memoryConversationId());
    }

    @Test
    void separatesHistoryByNamespaceTenantSubjectAndConversation() {
        var memory = mock(ChatMemory.class);
        var conversations = new AgentConversations("support", memory);
        var key = new AgentConversations.Key("tenant-a", "user-a", "conversation-a");

        var sameKey = conversations.request(key, "one").memoryConversationId();
        var otherTenant = conversations
            .request(new AgentConversations.Key("tenant-b", "user-a", "conversation-a"), "one")
            .memoryConversationId();
        var otherSubject = conversations
            .request(new AgentConversations.Key("tenant-a", "user-b", "conversation-a"), "one")
            .memoryConversationId();
        var otherConversation = conversations
            .request(new AgentConversations.Key("tenant-a", "user-a", "conversation-b"), "one")
            .memoryConversationId();
        var otherNamespace = new AgentConversations("billing", memory).request(key, "one").memoryConversationId();

        assertThat(List.of(sameKey, otherTenant, otherSubject, otherConversation, otherNamespace))
            .doesNotHaveDuplicates();
    }

}
