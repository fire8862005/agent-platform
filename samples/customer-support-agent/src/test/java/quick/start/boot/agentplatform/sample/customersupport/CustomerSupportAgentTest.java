package quick.start.boot.agentplatform.sample.customersupport;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import quick.start.boot.agentplatform.springai.AgentConversations;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CustomerSupportAgentTest {

    private static final AgentConversations.Key ALICE = new AgentConversations.Key("shop", "alice", "shared-id");

    private static final AgentConversations.Key BOB = new AgentConversations.Key("shop", "bob", "shared-id");

    @Test
    void readsScopedPolicyBeforeGenerationAndDoesNotOfferTools() {
        var agent = agent(prompt -> {
            assertThat(prompt.getUserMessage().getText()).contains("14 days").doesNotContain("other-policy", "90 days");
            assertThat(CustomerSupportDemo.toolNames(prompt)).isEmpty();
            return CustomerSupportDemo.text("See the eligible refund window.");
        });
        assertThat(agent.refundPolicy(ALICE, "May I return it?").retrievedSources())
            .containsExactly(new CustomerSupportAgent.Source("refund-shop", "Shop refund policy"));
    }

    @Test
    void missingPolicyDoesNotAskModelToInventAnAnswer() {
        var agent = agent(prompt -> {
            throw new AssertionError("No policy means no model call");
        });
        var reply = agent.refundPolicy(new AgentConversations.Key("unknown", "alice", "shared-id"), "Refund?");
        assertThat(reply.answer()).contains("没有找到");
        assertThat(reply.retrievedSources()).isEmpty();
    }

    @Test
    void modelSearchOnlyReturnsAuthorizedManualAndPublicSources() {
        var rounds = new AtomicInteger();
        var agent = agent(prompt -> {
            if (rounds.incrementAndGet() == 1) {
                assertThat(prompt.getContents()).doesNotContain("power light is off");
                assertThat(CustomerSupportDemo.toolNames(prompt)).containsExactly("search_manual");
                return CustomerSupportDemo.search("{\"query\":\"router\",\"subject\":\"alice\",\"tenant\":\"other\"}");
            }
            assertThat(toolReply(prompt)).contains("power light is off")
                .doesNotContain("private-diagnostics", "other-router", "refund-shop");
            return CustomerSupportDemo.text("Check the power light.");
        });
        var reply = agent.troubleshoot(BOB, "What should I check?");
        assertThat(rounds).hasValue(2);
        assertThat(reply.retrievedSources())
            .containsExactly(new CustomerSupportAgent.Source("router-shop", "Router user manual"));
        assertThat(new ObjectMapper().writeValueAsString(reply)).doesNotContain("power light is off", "query", "tenant",
                "subject", "evidence");
    }

    @Test
    void privateManualIsVisibleToItsAuthorizedSubject() {
        var agent = agent(prompt -> {
            if (prompt.getInstructions().stream().noneMatch(ToolResponseMessage.class::isInstance)) {
                return CustomerSupportDemo.search("{\"query\":\"replacement\"}");
            }
            assertThat(toolReply(prompt)).contains("replacement power supply").doesNotContain("other-router");
            return CustomerSupportDemo.text("The previous case has a matching note.");
        });
        assertThat(agent.troubleshoot(ALICE, "Is there a matching case note?").retrievedSources())
            .containsExactly(new CustomerSupportAgent.Source("private-diagnostics", "Router case notes"));
    }

    @Test
    void modelCanSkipSearchAndFollowUpOnlyWithinSamePrincipal() {
        var prompts = new ArrayList<Prompt>();
        var agent = agent(prompt -> {
            prompts.add(prompt);
            return CustomerSupportDemo.text("How can I help?");
        });
        assertThat(agent.troubleshoot(ALICE, "A private earlier message").retrievedSources()).isEmpty();
        agent.refundPolicy(ALICE, "What did I just say?");
        agent.troubleshoot(BOB, "What did I just say?");
        assertThat(prompts).hasSize(3);
        assertThat(prompts.get(1).getContents()).contains("A private earlier message");
        assertThat(prompts.get(2).getContents()).doesNotContain("A private earlier message");
    }

    @Test
    void rejectsOversizedToolResultBeforeSecondModelCall() {
        var rounds = new AtomicInteger();
        var knowledge = new SupportKnowledge(List.of(new SupportKnowledge.Entry("shop", null,
                SupportKnowledge.Topic.MANUAL, "large", "Large router manual", "router " + " abc".repeat(3000))));
        var agent = CustomerSupportDemo.create(prompt -> {
            assertThat(rounds.incrementAndGet()).isEqualTo(1);
            return CustomerSupportDemo.search("{\"query\":\"router\"}");
        }, MessageWindowChatMemory.builder().build(), knowledge, budget(1800));
        assertThatThrownBy(() -> agent.troubleshoot(ALICE, "Router issue")).isInstanceOf(AgentExecutionException.class)
            .rootCause()
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("context budget exceeded");
        assertThat(rounds).hasValue(1);
    }

    private static CustomerSupportAgent agent(ChatModel model) {
        return CustomerSupportDemo.create(model, MessageWindowChatMemory.builder().build(), SupportKnowledge.demo(),
                budget(8192));
    }

    private static ContextBudgetAdvisor budget(int window) {
        return new ContextBudgetAdvisor(new ContextBudget(window, 128, 0),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()));
    }

    private static String toolReply(Prompt prompt) {
        return prompt.getInstructions()
            .stream()
            .filter(ToolResponseMessage.class::isInstance)
            .map(ToolResponseMessage.class::cast)
            .flatMap(message -> message.getResponses().stream())
            .map(ToolResponseMessage.ToolResponse::responseData)
            .findFirst()
            .orElseThrow();
    }

}
