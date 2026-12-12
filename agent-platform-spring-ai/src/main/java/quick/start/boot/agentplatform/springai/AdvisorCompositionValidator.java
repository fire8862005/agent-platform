package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.MemoryAdvisor;
import org.springframework.ai.chat.client.advisor.api.ToolAdvisor;
import org.springframework.core.OrderComparator;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.util.ClassUtils;
import quick.start.boot.agentplatform.springai.AgentClientConfig.ManagedContextAdvisors;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;

/** 校验内置上下文/预算/工具循环与已知记忆、RAG Advisor 的组合唯一性、实例不可替换性与实际执行顺序约束。 */
final class AdvisorCompositionValidator {

    private static final String RAG_ADVISOR_CLASS_NAME = "org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor";

    private static final String CITED_RAG_ADVISOR_CLASS_NAME = "quick.start.boot.agentplatform.springai.rag.CitedRagAdvisor";

    private static final Class<?> RAG_ADVISOR_TYPE = loadOptionalType(RAG_ADVISOR_CLASS_NAME);

    private static final Class<?> CITED_RAG_ADVISOR_TYPE = RAG_ADVISOR_TYPE != null
            ? loadOptionalType(CITED_RAG_ADVISOR_CLASS_NAME) : null;

    record ValidatedBuild(Advisor citedRag, Advisor standaloneBudget) {
    }

    private AdvisorCompositionValidator() {
    }

    static void validate(List<Advisor> advisors, boolean managedContext, boolean hasAutoHistory) {
        validateInternal(advisors, null, null, managedContext, hasAutoHistory, false, null, null);
    }

    static ValidatedBuild validateBuild(List<Advisor> advisors, ManagedContextAdvisors expectedManagedContext,
            boolean hasAutoHistory, Advisor expectedManagedMemory) {
        return validateInternal(advisors, expectedManagedContext, null, expectedManagedContext != null, hasAutoHistory,
                false, null, expectedManagedMemory);
    }

    static void validateRequest(List<Advisor> advisors, ManagedContextAdvisors expectedManagedContext,
            Advisor expectedStandaloneBudget, boolean hasAutoHistory, Advisor expectedCitedRag,
            Advisor expectedManagedMemory) {
        validateInternal(advisors, expectedManagedContext, expectedStandaloneBudget, expectedManagedContext != null,
                hasAutoHistory, true, expectedCitedRag, expectedManagedMemory);
    }

    private static ValidatedBuild validateInternal(List<Advisor> advisors,
            ManagedContextAdvisors expectedManagedContext, Advisor expectedStandaloneBudget, boolean managedContext,
            boolean hasAutoHistory, boolean checkExpectedCitedRag, Advisor expectedCitedRag,
            Advisor expectedManagedMemory) {
        validateNoReservedHighestPriority(advisors);
        Advisor tool = findSingle(advisors, ToolAdvisor.class::isInstance, "ToolAdvisor");
        Advisor loop = findSingle(advisors, ContextAssemblyAdvisor::isManagedToolLoop, "ManagedToolLoopAdvisor");
        Advisor assembly = findSingle(advisors, ContextAssemblyAdvisor.class::isInstance, "ContextAssemblyAdvisor");
        Advisor budget = findSingle(advisors, ContextBudgetAdvisor.class::isInstance, "ContextBudgetAdvisor");
        Advisor citedRag = findSingle(advisors, AdvisorCompositionValidator::isCitedRag, "CitedRagAdvisor");
        validateCitedRagPresence(advisors, citedRag, checkExpectedCitedRag, expectedCitedRag);
        validateMemoryPresence(advisors, hasAutoHistory, expectedManagedMemory);
        validateManagedPresence(managedContext, expectedManagedContext, expectedStandaloneBudget, tool, loop, assembly,
                budget);
        validateOrdering(advisors, tool, loop, assembly, budget, citedRag);
        Advisor standaloneBudget = managedContext ? null : budget;
        return new ValidatedBuild(citedRag, standaloneBudget);
    }

    private static void validateNoReservedHighestPriority(List<Advisor> advisors) {
        for (Advisor advisor : advisors) {
            if (advisor instanceof ManagedToolsAdvisor) {
                continue;
            }
            if (advisor instanceof PriorityOrdered && advisor.getOrder() == Ordered.HIGHEST_PRECEDENCE) {
                throw new IllegalArgumentException(
                        "advisor must not reserve PriorityOrdered HIGHEST_PRECEDENCE: " + advisor.getName());
            }
        }
    }

    private static void validateMemoryPresence(List<Advisor> advisors, boolean hasAutoHistory,
            Advisor expectedManagedMemory) {
        if (hasAutoHistory
                && (expectedManagedMemory != null || advisors.stream().anyMatch(MemoryAdvisor.class::isInstance))) {
            throw new IllegalArgumentException("automatic conversation history cannot be combined with MemoryAdvisor");
        }
        if (expectedManagedMemory == null) {
            return;
        }
        List<Advisor> memories = advisors.stream().filter(MemoryAdvisor.class::isInstance).toList();
        if (memories.isEmpty()) {
            throw new IllegalArgumentException("managed MemoryAdvisor must not be removed");
        }
        if (memories.size() > 1) {
            throw new IllegalArgumentException("managed memory cannot be combined with another MemoryAdvisor");
        }
        if (memories.getFirst() != expectedManagedMemory) {
            throw new IllegalArgumentException("managed MemoryAdvisor must not be replaced");
        }
    }

    private static void validateCitedRagPresence(List<Advisor> advisors, Advisor citedRag,
            boolean checkExpectedCitedRag, Advisor expectedCitedRag) {
        if (checkExpectedCitedRag) {
            validateExpectedCitedRag(citedRag, expectedCitedRag);
        }
        if (citedRag != null && advisors.stream().anyMatch(AdvisorCompositionValidator::isNativeRag)) {
            throw new IllegalArgumentException("CitedRagAdvisor cannot be combined with another RAG advisor");
        }
    }

    private static void validateExpectedCitedRag(Advisor actual, Advisor expected) {
        if (expected == null) {
            if (actual != null) {
                throw new IllegalArgumentException("CitedRagAdvisor must be configured at build time");
            }
            return;
        }
        if (actual == null) {
            throw new IllegalArgumentException("CitedRagAdvisor must not be removed");
        }
        if (actual != expected) {
            throw new IllegalArgumentException("CitedRagAdvisor must not be replaced");
        }
    }

    private static Class<?> loadOptionalType(String className) {
        ClassLoader loader = AdvisorCompositionValidator.class.getClassLoader();
        return ClassUtils.isPresent(className, loader) ? ClassUtils.resolveClassName(className, loader) : null;
    }

    private static boolean isNativeRag(Advisor advisor) {
        return RAG_ADVISOR_TYPE != null && RAG_ADVISOR_TYPE.isInstance(advisor);
    }

    private static boolean isCitedRag(Advisor advisor) {
        return CITED_RAG_ADVISOR_TYPE != null && CITED_RAG_ADVISOR_TYPE.isInstance(advisor);
    }

    private static String knownRagName(Advisor advisor) {
        if (isCitedRag(advisor)) {
            return "CitedRagAdvisor";
        }
        if (isNativeRag(advisor)) {
            return "RetrievalAugmentationAdvisor";
        }
        return null;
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

    private static void validateManagedPresence(boolean managedContext, ManagedContextAdvisors expectedContext,
            Advisor expectedStandaloneBudget, Advisor tool, Advisor loop, Advisor assembly, Advisor budget) {
        if (managedContext) {
            validateExpectedContext(expectedContext, tool, loop, assembly, budget);
            return;
        }
        if (expectedStandaloneBudget != null) {
            validateStandaloneBudget(expectedStandaloneBudget, budget);
        }
    }

    private static void validateExpectedContext(ManagedContextAdvisors expected, Advisor tool, Advisor loop,
            Advisor assembly, Advisor budget) {
        if (Stream.of(tool, loop, assembly, budget).anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("managed context advisors must not be removed");
        }
        if (expected != null && !matchesExpectedContext(expected, tool, loop, assembly, budget)) {
            throw new IllegalArgumentException("managed context advisors must not be replaced");
        }
    }

    private static boolean matchesExpectedContext(ManagedContextAdvisors expected, Advisor tool, Advisor loop,
            Advisor assembly, Advisor budget) {
        return tool == expected.tool() && loop == expected.loop() && assembly == expected.assembly()
                && budget == expected.budget();
    }

    private static void validateStandaloneBudget(Advisor expected, Advisor actual) {
        if (actual == null) {
            throw new IllegalArgumentException("ContextBudgetAdvisor must not be removed");
        }
        if (actual != expected) {
            throw new IllegalArgumentException("ContextBudgetAdvisor must not be replaced");
        }
    }

    private static void validateOrdering(List<Advisor> advisors, Advisor tool, Advisor loop, Advisor assembly,
            Advisor budget, Advisor citedRag) {
        requireOrder(tool, loop, "ToolAdvisor must precede ManagedToolLoopAdvisor");
        requireOrder(loop, assembly, "ManagedToolLoopAdvisor must precede ContextAssemblyAdvisor");
        requireOrder(tool, assembly, "ToolAdvisor must precede ContextAssemblyAdvisor");
        requireOrder(assembly, budget, "ContextAssemblyAdvisor must precede ContextBudgetAdvisor");
        requireOrder(tool, budget, "ToolAdvisor must precede ContextBudgetAdvisor");
        requireOrder(citedRag, tool, "CitedRagAdvisor must precede ToolAdvisor");
        requireOrder(citedRag, loop, "CitedRagAdvisor must precede ManagedToolLoopAdvisor");
        validateMemoryBeforeRag(advisors);
        validateAugmentingAdvisors(advisors, tool, loop, assembly, budget);
    }

    private static void validateMemoryBeforeRag(List<Advisor> advisors) {
        for (Advisor memory : advisors) {
            if (!(memory instanceof MemoryAdvisor)) {
                continue;
            }
            for (Advisor rag : advisors) {
                String ragName = knownRagName(rag);
                if (ragName != null) {
                    requireOrder(memory, rag, "MemoryAdvisor must precede " + ragName);
                }
            }
        }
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
        return knownRagName(advisor);
    }

    private static void validateAugmentingOrder(Advisor advisor, String name, Advisor tool, Advisor loop,
            Advisor assembly, Advisor budget) {
        requireOrder(advisor, assembly, name + " must precede ContextAssemblyAdvisor");
        requireOrder(advisor, budget, name + " must precede ContextBudgetAdvisor");
        rejectSameOrder(advisor, tool, name + " must not share order with ToolAdvisor");
        rejectSameOrder(advisor, loop, name + " must not share order with ManagedToolLoopAdvisor");
        if (tool != null && loop != null && compareOrder(advisor, tool) > 0 && compareOrder(advisor, loop) < 0) {
            throw new IllegalArgumentException(name + " must not sit between ToolAdvisor and ManagedToolLoopAdvisor");
        }
    }

    /**
     * 与 Spring AI DefaultAroundAdvisorChain 一致，使用 OrderComparator（先 PriorityOrdered 再
     * order 数值）。
     */
    private static int compareOrder(Advisor first, Advisor second) {
        return OrderComparator.INSTANCE.compare(first, second);
    }

    private static void requireOrder(Advisor first, Advisor second, String message) {
        if (first != null && second != null && compareOrder(first, second) >= 0) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void rejectSameOrder(Advisor first, Advisor second, String message) {
        if (first != null && second != null && compareOrder(first, second) == 0) {
            throw new IllegalArgumentException(message);
        }
    }

}
