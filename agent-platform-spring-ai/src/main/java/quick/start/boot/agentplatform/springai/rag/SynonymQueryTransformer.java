package quick.start.boot.agentplatform.springai.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;

/**
 * 零延迟内存领域同义词扩展器，实现 Spring AI 原生 {@link QueryTransformer}。
 * <p>
 * 针对企业内部缩写、别名或专业术语（如 {@code SSO -> 单点登录}、{@code 报销 -> 费用报销 差旅补贴}）， 在检索前以微秒级开销补齐同义词并受
 * {@code maxAddedTerms} 上限保护，同时完整保留 {@code query.history()} 与 {@code query.context()}。
 */
public final class SynonymQueryTransformer implements QueryTransformer {

    public static final int DEFAULT_MAX_ADDED_TERMS = 8;

    private final List<CompiledRule> rules;

    private final int maxAddedTerms;

    private SynonymQueryTransformer(Builder builder) {
        this.rules = compileRules(builder.entries);
        this.maxAddedTerms = builder.maxAddedTerms;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public Query transform(Query query) {
        Objects.requireNonNull(query, "query");
        String text = query.text();
        if (text == null || text.isBlank() || rules.isEmpty()) {
            return query;
        }
        List<String> added = collectAdditions(text);
        if (added.isEmpty()) {
            return query;
        }
        String expanded = text + " " + String.join(" ", added);
        return query.mutate().text(expanded).build();
    }

    private List<String> collectAdditions(String text) {
        var added = new ArrayList<String>();
        var seenNormalized = new LinkedHashSet<String>();
        for (CompiledRule rule : rules) {
            if (!rule.pattern().matcher(text).find()) {
                continue;
            }
            for (SynonymCandidate candidate : rule.candidates()) {
                if (added.size() >= maxAddedTerms) {
                    return added;
                }
                if (seenNormalized.contains(candidate.normalized()) || candidate.pattern().matcher(text).find()) {
                    continue;
                }
                seenNormalized.add(candidate.normalized());
                added.add(candidate.term());
            }
        }
        return added;
    }

    private static List<CompiledRule> compileRules(Map<String, LinkedHashSet<String>> entries) {
        var compiled = new ArrayList<CompiledRule>(entries.size());
        for (Map.Entry<String, LinkedHashSet<String>> entry : entries.entrySet()) {
            String trigger = entry.getKey();
            var candidates = new ArrayList<SynonymCandidate>(entry.getValue().size());
            for (String synonym : entry.getValue()) {
                if (synonym.equalsIgnoreCase(trigger)) {
                    continue;
                }
                candidates.add(new SynonymCandidate(synonym, normalize(synonym), compileBoundaryPattern(synonym)));
            }
            if (!candidates.isEmpty()) {
                compiled.add(new CompiledRule(compileBoundaryPattern(trigger), List.copyOf(candidates)));
            }
        }
        return List.copyOf(compiled);
    }

    private static Pattern compileBoundaryPattern(String term) {
        StringBuilder regex = new StringBuilder();
        if (isAsciiWordChar(term.charAt(0))) {
            regex.append("(?<![A-Za-z0-9_])");
        }
        regex.append(Pattern.quote(term));
        if (isAsciiWordChar(term.charAt(term.length() - 1))) {
            regex.append("(?![A-Za-z0-9_])");
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static boolean isAsciiWordChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_';
    }

    private static String normalize(String term) {
        return term.toLowerCase(Locale.ROOT);
    }

    private record CompiledRule(Pattern pattern, List<SynonymCandidate> candidates) {
    }

    private record SynonymCandidate(String term, String normalized, Pattern pattern) {
    }

    public static final class Builder {

        private final LinkedHashMap<String, LinkedHashSet<String>> entries = new LinkedHashMap<>();

        private int maxAddedTerms = DEFAULT_MAX_ADDED_TERMS;

        private Builder() {
        }

        /** 单向同义词规则：命中 {@code trigger} 时追加 {@code synonyms}。 */
        public Builder synonym(String trigger, String... synonyms) {
            Objects.requireNonNull(synonyms, "synonyms");
            return synonym(trigger, List.of(synonyms));
        }

        /** 单向同义词规则：命中 {@code trigger} 时追加 {@code synonyms}。 */
        public Builder synonym(String trigger, List<String> synonyms) {
            String cleanTrigger = requireNonBlankTerm(trigger, "trigger");
            Objects.requireNonNull(synonyms, "synonyms");
            LinkedHashSet<String> target = entries.computeIfAbsent(cleanTrigger, ignored -> new LinkedHashSet<>());
            for (String candidate : synonyms) {
                String clean = requireNonBlankTerm(candidate, "synonym");
                if (!clean.equalsIgnoreCase(cleanTrigger)) {
                    target.add(clean);
                }
            }
            return this;
        }

        /** 批量注册单向同义词词典。 */
        public Builder synonyms(Map<String, List<String>> dictionary) {
            Objects.requireNonNull(dictionary, "dictionary");
            dictionary.forEach(this::synonym);
            return this;
        }

        /** 双向同义词组：组内任意词命中时，自动追加组内其余词。 */
        public Builder group(String... terms) {
            Objects.requireNonNull(terms, "terms");
            var cleanTerms = new ArrayList<String>(terms.length);
            for (String term : terms) {
                cleanTerms.add(requireNonBlankTerm(term, "term"));
            }
            for (String trigger : cleanTerms) {
                synonym(trigger, cleanTerms);
            }
            return this;
        }

        public Builder maxAddedTerms(int maxAddedTerms) {
            this.maxAddedTerms = RagDiagnostics.requirePositive(maxAddedTerms, "maxAddedTerms");
            return this;
        }

        public SynonymQueryTransformer build() {
            return new SynonymQueryTransformer(this);
        }

        private static String requireNonBlankTerm(String term, String field) {
            return RagDiagnostics.requireNonBlank(term, field).trim();
        }

    }

}
