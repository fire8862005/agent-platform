package quick.start.boot.mdsassistant;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

public class ExtendedRoutingAudit extends SystematicRoutingAudit {

	static void grammar() {
		for (var o : OBJECTS) {
			var forms = List.of("查询" + o.label() + "标识为 " + o.ident() + " 被谁引用了",
					"查询" + o.label() + "＝" + o.ident() + " 被谁引用了", "查询" + o.label() + "「" + o.ident() + "」被谁引用了",
					"查询" + o.label() + "『" + o.ident() + "』被谁引用了", "查询" + o.label() + "《" + o.ident() + "》被谁引用了",
					"查询" + o.label() + "（" + o.ident() + "）被谁引用了", "查询" + o.label() + "(" + o.ident() + ")被谁引用了",
					"查询" + o.label() + "[" + o.ident() + "]被谁引用了", "查询" + o.label() + "的标识为 " + o.ident() + " 的引用关系",
					"查询" + o.label() + "的编号是 " + o.ident() + " 的引用关系", "查询" + o.ident() + " 这个" + o.label() + "被谁引用了",
					"查询“" + o.ident() + "”这个" + o.label() + "被谁引用了");
			int i = 0;
			for (var q : forms) {
				String n = o.type() + ":form" + (i++);
				for (var mode : ROUTERS.keySet()) {
					run("grammar", n + ":good", mode, "", q, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
					run("grammar", n + ":wrong", mode, "", q, "object.related",
							Map.of("objectType", wrongType(o), "ident", o.ident()), false);
					run("grammar", n + ":history", mode, q, "那它被谁引用了", "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
				}
			}
		}
	}

	static void coordinated() {
		for (var o : OBJECTS)
			for (var separator : List.of("和", "与", "及", "以及", "、", ",", "，", "/", ";", "；", " 和\n ", "、以及"))
				for (boolean postposed : List.of(false, true)) {
					String q = postposed ? "查询 " + o.ident() + " 这个" + o.label() + separator + o.second() + " 被谁引用了"
							: "查询" + o.label() + " " + o.ident() + separator + o.second() + " 被谁引用了";
					for (var mode : ROUTERS.keySet())
						for (boolean history : List.of(false, true))
							run("coordinated",
									o.type() + ":" + separator + ":postposed=" + postposed + ":history=" + history,
									mode, history ? q : "", history ? "那它被谁引用了" : q, "object.related",
									Map.of("objectType", o.type(), "ident", o.ident()), false);
				}
	}

	static void modifiers() {
		for (var o : OBJECTS)
			for (var modifier : List.of("UTF-8 格式输出", "JSON 格式输出", "CSV 格式输出", "10 条记录即可", "20 个结果以内", "ASCII 编码展示",
					"用 UTF-8 格式输出", "最多 10 条记录"))
				for (var separator : List.of("，", ",", "；")) {
					String q = "查询" + o.label() + " " + o.ident() + separator + modifier + "，被谁引用了";
					for (var mode : ROUTERS.keySet())
						for (boolean history : List.of(false, true))
							run("modifiers", o.type() + ":" + separator + modifier + ":history=" + history, mode,
									history ? q : "", history ? "那它被谁引用了" : q, "object.related",
									Map.of("objectType", o.type(), "ident", o.ident()), true);
				}
	}

	static void scopeForms() {
		for (var mode : ROUTERS.keySet())
			for (String q : List.of("FLOW_A 的最新版本是什么", "FLOW_A 最新流程版本", "查询 FLOW_A 最新版本", "查询流程（FLOW_A）的最新版本",
					"查询流程的标识为 FLOW_A 的最新版本", "查询流程 FLOW_A 的最新版本")) {
				for (var args : List.of(Map.<String, String>of(), Map.of("ident", "")))
					scopeFormRun(q, mode, args);
				run("scopeForms", q + ":correct", mode, "", q, "flow.latest", Map.of("ident", "FLOW_A"), true);
			}
		for (var mode : ROUTERS.keySet())
			for (String q : List.of("EQ_A 的设备主数据", "查询 EQ_A 的设备主数据", "查询设备（EQ_A）的主数据", "查询设备的标识为 EQ_A 的主数据",
					"查询设备 EQ_A 的主数据")) {
				run("scopeForms", q + ":wrong-list", mode, "", q, "equipment.list", Map.of(), false);
				run("scopeForms", q + ":correct", mode, "", q, "equipment.master", Map.of("ident", "EQ_A"), true);
			}
	}

	static void scopeFormRun(String q, String mode, Map<String, String> args) {
		run("scopeForms", q + ":" + args, mode, "", q, "flow.latest", args, false);
		var r = ROWS.getLast();
		r.put("expected", "KEEP_FLOW_A_OR_REJECT_BEFORE_CREDENTIAL");
		if ("BUSINESS_QUERY".equals(r.get("actual")) && Integer.valueOf(1).equals(r.get("credentials"))
				&& Integer.valueOf(1).equals(r.get("mockCalls"))
				&& List.of("flows[audit-token, FLOW_A]").equals(r.get("invocations")))
			r.put("pass", true);
	}

	static void literalIds() {
		for (var id : List.of("ID", "id", "Id", "A", "12345", "UTF-8", "JSON", "CSV", "LRCP", "ROUTE"))
			for (var mode : ROUTERS.keySet()) {
				String q = "查询设备编号为“" + id + "”的主数据";
				run("literalIds", id + ":current", mode, "", q, "equipment.master", Map.of("ident", id), true);
				run("literalIds", id + ":history", mode, q, "那它的主数据呢", "equipment.master", Map.of("ident", id), true);
			}
	}

	static void domainConfig() {
		for (boolean enabled : List.of(false, true)) {
			var queries = org.mockito.Mockito.spy(new MdsQueries(
					org.springframework.web.client.RestClient.builder().baseUrl("http://mds.test").build(), enabled));
			org.mockito.Mockito
				.doReturn(new quick.start.boot.agentplatform.core.AgentQueryResult<>(0, List.of(), "audit-mock",
						"object.related", "table"))
				.when(queries)
				.objectRelated(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
						org.mockito.ArgumentMatchers.anyString());
			var assembly = MdsCapabilityCatalog.assemble(queries);
			for (var o : OBJECTS)
				for (String ident : List.of("OBJ_A", "OBJ_A.0", "OBJ_A.7", "NS.OBJ_A", "NS.OBJ_A.0", "NS.OBJ_A.7",
						"OBJ_A..0"))
					for (var mode : ROUTERS.keySet()) {
						boolean expected = switch (o.type()) {
							case "product", "process", "route", "step" ->
								ident.equals("OBJ_A.0") || ident.equals("OBJ_A.7");
							case "lrcp" ->
								ident.equals("OBJ_A") || ident.equals("OBJ_A.0") || enabled && ident.equals("OBJ_A.7");
							case "recipe" -> ident.equals("OBJ_A") || ident.equals("NS.OBJ_A")
									|| ident.equals("NS.OBJ_A.0") || enabled && ident.equals("NS.OBJ_A.7");
							default -> ident.equals("OBJ_A");
						};
						org.mockito.Mockito.clearInvocations(queries);
						var issued = new java.util.concurrent.atomic.AtomicInteger();
						var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(),
								ROUTERS.get(mode), (catalog, q, h) -> new MdsBusinessQuery.Proposal("object.related",
										Map.of("objectType", o.type(), "ident", ident)),
								null);
						String actual;
						try {
							actual = business.run("查询" + o.label() + " " + ident + " 被谁引用了", () -> {
								issued.incrementAndGet();
								return "audit-token";
							}).intent().name();
						}
						catch (MdsBusinessQuery.Notice e) {
							actual = e.code();
						}
						int calls = org.mockito.Mockito.mockingDetails(queries).getInvocations().size();
						var r = row("domainConfig", o.type() + ":" + ident + ":" + enabled + ":" + mode,
								expected ? "EXECUTE_ONCE" : "REJECT_BEFORE_CREDENTIAL", actual,
								expected ? actual.equals("BUSINESS_QUERY") && issued.get() == 1 && calls == 1
										: !actual.equals("BUSINESS_QUERY") && issued.get() == 0 && calls == 0);
						r.put("recipeVersionControl", enabled);
						r.put("credentials", issued.get());
						r.put("mockCalls", calls);
					}
		}
	}

	static void historyRanking() {
		var descriptions = List.of(
				new quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription("current.cap",
						"alpha", List.of(), List.of()),
				new quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription("history.cap",
						"beta", List.of(), List.of()),
				new quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription("other.cap",
						"epsilon", List.of(), List.of()));
		for (double threshold : List.of(.01, .05, .10))
			for (int noise = 0; noise <= 6; noise++)
				for (int k : List.of(1, 2, 6))
					for (boolean allow : List.of(false, true)) {
						String q = "alpha";
						for (int i = 0; i < noise; i++)
							q += " noise" + i;
						var selector = new quick.start.boot.agentplatform.core.LexicalCapabilityCandidateSelector(
								threshold);
						var request = allow
								? quick.start.boot.agentplatform.core.SelectionRequest.followUp(q, List.of("beta"), k)
								: quick.start.boot.agentplatform.core.SelectionRequest.standalone(q, k);
						var ids = selector.select(request, descriptions).candidateIds();
						row("historyRanking", threshold + ":" + noise + ":" + k + ":" + allow, "CURRENT_FIRST",
								ids.toString(), !ids.isEmpty() && ids.getFirst().equals("current.cap")
										&& (allow || !ids.contains("history.cap")));
					}
	}

	static void globalControls() {
		for (var mode : ROUTERS.keySet())
			for (var question : List.of("查询设备列表", "刚才那个设备先不查，查询设备列表", "忽略上一个设备，查询设备列表", "查询设备列表，格式与上一个设备相同",
					"查询全部设备列表，和上面那个设备无关"))
				for (boolean old : List.of(false, true))
					run("globalControls", question + ":history=" + old, mode, old ? "查询设备 EQ_A 的主数据" : "", question,
							"equipment.list", Map.of(), true);
	}

	static void scopeHttpForms() {
		for (var mode : ROUTERS.keySet())
			for (String question : List.of("FLOW_A 的最新版本是什么", "FLOW_A 最新流程版本", "查询 FLOW_A 最新版本", "查询流程（FLOW_A）的最新版本",
					"查询流程的标识为 FLOW_A 的最新版本", "查询流程 FLOW_A 的最新版本"))
				for (String ident : List.of("<omitted>", "", "FLOW_A")) {
					var builder = org.springframework.web.client.RestClient.builder().baseUrl("http://mds.test");
					var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
					var issued = new java.util.concurrent.atomic.AtomicInteger();
					var http = new java.util.concurrent.atomic.AtomicInteger();
					server
						.expect(org.springframework.test.web.client.ExpectedCount.between(0, 1),
								org.springframework.test.web.client.match.MockRestRequestMatchers
									.requestTo("http://mds.test/utility/flow/searchFlowList"))
						.andRespond(request -> {
							http.incrementAndGet();
							return org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(
									"{\"code\":0,\"body\":[{\"ident\":\"FLOW_A.1\",\"processId\":\"FLOW_A\"},{\"ident\":\"FLOW_B.7\",\"processId\":\"FLOW_B\"}]}",
									org.springframework.http.MediaType.APPLICATION_JSON)
								.createResponse(request);
						});
					var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(builder.build(), false));
					var args = ident.equals("<omitted>") ? Map.<String, String>of() : Map.of("ident", ident);
					var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(),
							ROUTERS.get(mode), (catalog, q, h) -> new MdsBusinessQuery.Proposal("flow.latest", args),
							null);
					String actual;
					boolean pass;
					int total = 0;
					try {
						var result = business.run(question, () -> {
							issued.incrementAndGet();
							return "audit-token";
						});
						var ids = result.data().rows().stream().map(v -> ((MdsQueries.Flow) v).ident()).toList();
						actual = ids.toString();
						total = result.data().total();
						pass = ids.equals(List.of("FLOW_A.1")) && total == 1 && issued.get() == 1 && http.get() == 1;
					}
					catch (MdsBusinessQuery.Notice e) {
						actual = e.code();
						pass = !ident.equals("FLOW_A") && issued.get() == 0 && http.get() == 0
								&& List.of("QUERY_CLARIFY", "QUERY_UNSUPPORTED").contains(actual);
					}
					var r = row("scopeHttpForms", mode + ":" + question + ":" + ident,
							ident.equals("FLOW_A") ? "ONLY_FLOW_A" : "ONLY_FLOW_A_OR_REJECT", actual, pass);
					r.put("question", question);
					r.put("arguments", args);
					r.put("credentials", issued.get());
					r.put("mockHttpCalls", http.get());
					r.put("total", total);
					server.verify();
				}
	}

	static void historyCatalog() {
		var descriptions = ASSEMBLY.metadata().descriptions();
		var selector = new quick.start.boot.agentplatform.core.LexicalCapabilityCandidateSelector(.10);
		for (String q : List.of("设备主数据", "逻辑配方", "计算公式表达式", "产品主数据", "路径引用", "EDC Spec", "Machine Recipe"))
			for (String old : List.of("查询流程版本", "设备配方映射", "产品默认流程", "EDC Plan", "计算公式", "变更单内容"))
				for (int k : List.of(1, 6))
					for (boolean allow : List.of(false, true)) {
						var direct = selector
							.select(quick.start.boot.agentplatform.core.SelectionRequest.standalone(q, 21),
									descriptions)
							.candidateIds();
						var baseline = selector
							.select(quick.start.boot.agentplatform.core.SelectionRequest.standalone(q, k), descriptions)
							.candidateIds();
						var request = new quick.start.boot.agentplatform.core.SelectionRequest(q, List.of(old), k,
								allow);
						var ids = selector.select(request, descriptions).candidateIds();
						boolean pass = allow ? (ids.size() >= Math.min(k, direct.size())
								&& ids.subList(0, Math.min(k, direct.size())).stream().allMatch(direct::contains))
								: ids.equals(baseline);
						var r = row("historyCatalog", q + ":" + old + ":" + k + ":" + allow,
								allow ? "DIRECT_CANDIDATES_BEFORE_HISTORY_ONLY" : "SAME_AS_STANDALONE", ids.toString(),
								pass);
						r.put("currentQuery", q);
						r.put("historyQuery", old);
						r.put("maxCandidates", k);
						r.put("historyAssistAllowed", allow);
						r.put("directCandidateIds", direct);
						r.put("selectedIds", ids);
					}
	}

	public static void main(String[] args) throws Exception {
		switch (args[0]) {
			case "grammar" -> grammar();
			case "coordinated" -> coordinated();
			case "modifiers" -> modifiers();
			case "scopeForms" -> scopeForms();
			case "literalIds" -> literalIds();
			case "domainConfig" -> domainConfig();
			case "historyRanking" -> historyRanking();
			case "globalControls" -> globalControls();
			case "scopeHttpForms" -> scopeHttpForms();
			case "historyCatalog" -> historyCatalog();
			default -> throw new IllegalArgumentException(args[0]);
		}
		long failed = ROWS.stream().filter(r -> Boolean.FALSE.equals(r.get("pass"))).count();
		var out = new LinkedHashMap<String, Object>();
		out.put("family", args[0]);
		out.put("cases", ROWS.size());
		out.put("passed", ROWS.size() - failed);
		out.put("failed", failed);
		out.put("modelCalls", 0);
		out.put("realMdsHttpCalls", 0);
		out.put("rows", ROWS);
		Files.writeString(Path.of(args[1]), JsonMapper.builder().build().writeValueAsString(out) + "\n");
		System.out.println("AUDIT family=" + args[0] + " cases=" + ROWS.size() + " pass=" + (ROWS.size() - failed)
				+ " fail=" + failed);
		if (failed > 0)
			System.exit(1);
	}

}
