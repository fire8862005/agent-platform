package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.MemoryAdvisor;
import org.springframework.ai.chat.client.advisor.api.ToolAdvisor;
import org.springframework.util.ClassUtils;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;

/** 校验内置上下文/预算/工具循环与已知记忆、RAG Advisor 的组合唯一性与顺序约束。 */
final class AdvisorCompositionValidator {

    private static final String RAG_ADVISOR_CLASS_NAME = "org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor";

    private static final Class<?> RAG_ADVISOR_TYPE = loadOptionalType(RAG_ADVISOR_CLASS_NAME);

    private AdvisorCompositionValidator() {
    }

    static void validate(List<Advisor> advisors, boolean managedContext, boolean hasAutoHistory) {
        Advisor tool = findSingle(advisors, ToolAdvisor.class::isInstance, "ToolAdvisor");
        Advisor loop = findSingle(advisors, ContextAssemblyAdvisor::isManagedToolLoop, "ManagedToolLoopAdvisor");
        Advisor assembly = findSingle(advisors, ContextAssemblyAdvisor.class::isInstance, "ContextAssemblyAdvisor");
        Advisor budget = findSingle(advisors, ContextBudgetAdvisor.class::isInstance, "ContextBudgetAdvisor");
        if (hasAutoHistory && advisors.stream().anyMatch(MemoryAdvisor.class::isInstance)) {
            throw new IllegalArgumentException("automatic conversation history cannot be combined with MemoryAdvisor");
        }
        validateManagedPresence(managedContext, tool, loop, assembly, budget);
        validateOrdering(advisors, tool, loop, assembly, budget);
    }

    private static Class<?> loadOptionalType(String className) {
        ClassLoader loader = AdvisorCompositionValidator.class.getClassLoader();
        return ClassUtils.isPresent(className, loader) ? ClassUtils.resolveClassName(className, loader) : null;
    }

    private static Advisor findSingle(List<Advisor> advisors, Predicate<Advisor> match, String name) {
        Advisor found = null;
        for (Advisor advisor : advisors) {
            if (!match.test(advisor)) {
                continue;
            }
            if (found != null) {
                throw new IllegalArgumentException("duplicate built-in advisor: " + name);
            }
            found = advisor;
        }
        return found;
    }

    private static void validateManagedPresence(boolean managedContext, Advisor... required) {
        if (managedContext && Stream.of(required).anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("managed context advisors must not be removed");
        }
    }

    private static void validateOrdering(List<Advisor> advisors, Advisor tool, Advisor loop, Advisor assembly,
            Advisor budget) {
        requireOrder(tool, loop, "ToolAdvisor must precede ManagedToolLoopAdvisor");
        requireOrder(loop, assembly, "ManagedToolLoopAdvisor must precede ContextAssemblyAdvisor");
        requireOrder(tool, assembly, "ToolAdvisor must precede ContextAssemblyAdvisor");
        requireOrder(assembly, budget, "ContextAssemblyAdvisor must precede ContextBudgetAdvisor");
        requireOrder(tool, budget, "ToolAdvisor must precede ContextBudgetAdvisor");
        validateAugmentingAdvisors(advisors, tool, loop, assembly, budget);
    }

    private static void validateAugmentingAdvisors(List<Advisor> advisors, Advisor tool, Advisor loop, Advisor assembly,
            Advisor budget) {
        for (Advisor advisor : advisors) {
            String knownName = knownMessageAugmentingName(advisor);
            if (knownName != null) {
                validateAugmentingOrder(advisor, knownName, tool, loop, assembly, budget);
            }
        }
    }

    private static String knownMessageAugmentingName(Advisor advisor) {
        if (advisor instanceof MemoryAdvisor) {
            return "MemoryAdvisor";
        }
        if (RAG_ADVISOR_TYPE != null && RAG_ADVISOR_TYPE.isInstance(advisor)) {
            return "RetrievalAugmentationAdvisor";
        }
        return null;
    }

    private static void validateAugmentingOrder(Advisor advisor, String name, Advisor tool, Advisor loop,
            Advisor assembly, Advisor budget) {
        requireOrder(advisor, assembly, name + " must precede ContextAssemblyAdvisor");
        requireOrder(advisor, budget, name + " must precede ContextBudgetAdvisor");
        rejectSameOrder(advisor, tool, name + " must not share order with ToolAdvisor");
        rejectSameOrder(advisor, loop, name + " must not share order with ManagedToolLoopAdvisor");
        if (tool != null && loop != null && advisor.getOrder() > tool.getOrder()
                && advisor.getOrder() < loop.getOrder()) {
            throw new IllegalArgumentException(name + " must not sit between ToolAdvisor and ManagedToolLoopAdvisor");
        }
    }

    private static void requireOrder(Advisor first, Advisor second, String message) {
        if (first != null && second != null && first.getOrder() >= second.getOrder()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void rejectSameOrder(Advisor first, Advisor second, String message) {
        if (first != null && second != null && first.getOrder() == second.getOrder()) {
            throw new IllegalArgumentException(message);
        }
    }

}
