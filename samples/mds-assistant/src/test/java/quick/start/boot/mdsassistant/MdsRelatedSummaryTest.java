package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MdsRelatedSummaryTest {

    @ParameterizedTest
    @MethodSource("reports")
    void summarizesActualReportCountsWithoutClaimingObjectExistence(List<?> rows, String expected) {
        var metadata = MdsCapabilityCatalog.assemble(mock(MdsQueries.class)).metadata();
        var result = new AgentQueryResult<>(rows.size(), rows, "related-source", MdsCapabilityCatalog.OBJECT_RELATED,
                "detail");
        assertThat(metadata.meta(MdsCapabilityCatalog.OBJECT_RELATED).summarizer().apply(result, "ignored-input"))
            .isEqualTo(expected);
    }

    private static Stream<Arguments> reports() {
        String empty = "已返回对象 ROUTE.2 的关联报告：未发现被引用或上游依赖记录（MDS 关联接口不校验对象是否存在），明细见下方。";
        return Stream.of(Arguments.of(List.of(), "未返回对象关联影响面记录。"),
                Arguments.of(List.of("unexpected-row"), "未返回对象关联影响面记录。"), Arguments.of(report(), empty),
                Arguments.of(report(0), empty), Arguments.of(report(0, 0), empty),
                Arguments.of(report(12), "对象 ROUTE.2 的关联影响面：被引用 12 条，上游依赖 0 条，明细见下方。"),
                Arguments.of(report(0, 34), "对象 ROUTE.2 的关联影响面：被引用 0 条，上游依赖 34 条，明细见下方。"),
                Arguments.of(report(12, 0), "对象 ROUTE.2 的关联影响面：被引用 12 条，上游依赖 0 条，明细见下方。"),
                Arguments.of(report(12, 34, 99), "对象 ROUTE.2 的关联影响面：被引用 12 条，上游依赖 34 条，明细见下方。"));
    }

    private static List<MdsDetailProjections.DetailOverview> report(Integer... counts) {
        var sections = Stream.of(counts)
            .map(count -> new MdsDetailProjections.DetailSection("关联记录", count, List.of(), List.of(), "", ""))
            .toList();
        return List.of(new MdsDetailProjections.DetailOverview("ROUTE.2", List.of(), sections, List.of()));
    }

}
