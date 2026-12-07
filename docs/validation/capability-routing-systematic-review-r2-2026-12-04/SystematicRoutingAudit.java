package quick.start.boot.mdsassistant;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import quick.start.boot.agentplatform.core.*;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.mockito.Mockito.*;
import tools.jackson.databind.json.JsonMapper;

/** Standalone deterministic audit; never contacts a model or a real MDS endpoint. */
public class SystematicRoutingAudit {

	record ObjectCase(String type, String label, String ident, String second) {
	}

	static final List<ObjectCase> OBJECTS = List.of(new ObjectCase("product", "产品", "PROD_A.0", "PROD_B.0"),
			new ObjectCase("process", "流程", "FLOW_A.0", "FLOW_B.0"),
			new ObjectCase("route", "路径", "ROUTE_A.0", "ROUTE_B.0"),
			new ObjectCase("step", "步骤", "STEP_A.0", "STEP_B.0"), new ObjectCase("equipment", "设备", "EQ_A", "EQ_B"),
			new ObjectCase("lrcp", "逻辑配方", "LRCP_A", "LRCP_B"),
			new ObjectCase("recipe", "机台配方", "NS.RCP_A.0", "NS.RCP_B.0"),
			new ObjectCase("edc_plan", "EDC Plan", "PLAN_A", "PLAN_B"),
			new ObjectCase("edc_spec", "EDC 规格", "SPEC_A", "SPEC_B"), new ObjectCase("cn", "变更单", "CN_A", "CN_B"));
	static final List<Map<String, Object>> ROWS = new ArrayList<>();
	static String currentCapability = "";
	static final MdsQueries QUERIES = mock(MdsQueries.class, call -> {
		if (call.getMethod().getReturnType().equals(AgentQueryResult.class))
			return new AgentQueryResult<>(0, List.of(), "audit-mock", currentCapability, "table");
		return org.mockito.Answers.RETURNS_DEFAULTS.answer(call);
	});
	static final MdsCapabilityCatalog.Assembly ASSEMBLY = MdsCapabilityCatalog.assemble(QUERIES);
	static final Map<String, CapabilityRouter> ROUTERS = new LinkedHashMap<>();
	static {
		var app = new MdsAssistant();
		ROUTERS.put("AUTO",
				app.mdsCapabilityRouter(new MdsAssistant.PlannerRoutingProperties(null, null, null, null, null)));
		ROUTERS.put("FULL", app.mdsCapabilityRouter(
				new MdsAssistant.PlannerRoutingProperties(CapabilityRoutingMode.FULL, 6, 3000, null, null)));
	}

	static List<JdbcMdsConversationStore.Turn> history(String h) {
		return h.isEmpty() ? List.of() : List.of(new JdbcMdsConversationStore.Turn(h, "已返回结果", Instant.EPOCH));
	}

	static String question(ObjectCase o) {
		return "查询" + o.label() + " " + o.ident() + " 被谁引用了";
	}

	static String wrongType(ObjectCase o) {
		return o.type().equals("process") ? "step" : "process";
	}

	static boolean realIdentValid(String type, String ident) {
		try {
			MdsObjectType.requireRelatedType(type).resolve(ident, false);
			return true;
		}
		catch (RuntimeException e) {
			return false;
		}
	}

	static Map<String, Object> row(String family, String name, String expected, String actual, boolean pass) {
		var r = new LinkedHashMap<String, Object>();
		r.put("family", family);
		r.put("name", name);
		r.put("expected", expected);
		r.put("actual", actual);
		r.put("pass", pass);
		ROWS.add(r);
		return r;
	}

	static void run(String family, String name, String mode, String h, String q, String cap, Map<String, String> args,
			boolean expectedExecute) {
		currentCapability = cap;
		clearInvocations(QUERIES);
		var issued = new AtomicInteger();
		var rendered = new String[] { "" };
		var business = new MdsBusinessQuery(ASSEMBLY.metadata(), ASSEMBLY.plannerExecutor(), ROUTERS.get(mode),
				(catalog, msg, old) -> {
					rendered[0] = catalog;
					return new MdsBusinessQuery.Proposal(cap, args);
				}, null);
		String actual;
		try {
			actual = business.run(q, () -> {
				issued.incrementAndGet();
				return "audit-token";
			}, history(h)).intent().name();
		}
		catch (MdsBusinessQuery.Notice e) {
			actual = e.code();
		}
		catch (Throwable e) {
			actual = "ERROR:" + e.getClass().getSimpleName() + ":" + e.getMessage();
		}
		var calls = mockingDetails(QUERIES).getInvocations();
		int count = calls.size();
		boolean executed = actual.equals("BUSINESS_QUERY");
		boolean pass = expectedExecute ? executed && issued.get() == 1 && count == 1
				: !executed && !actual.startsWith("ERROR:") && issued.get() == 0 && count == 0;
		var r = row(family, name, expectedExecute ? "EXECUTE_ONCE" : "REJECT_BEFORE_CREDENTIAL", actual, pass);
		r.put("mode", mode);
		r.put("history", h);
		r.put("question", q);
		r.put("capability", cap);
		r.put("arguments", args);
		r.put("credentials", issued.get());
		r.put("mockCalls", count);
		r.put("invocations",
				calls.stream().map(i -> i.getMethod().getName() + Arrays.toString(i.getArguments())).toList());
		r.put("context", MdsTurnContext.resolve(q, history(h)).toString());
		r.put("targetInPrompt", rendered[0].lines().anyMatch(l -> l.startsWith(cap + ":")));
		if (args.containsKey("objectType"))
			r.put("domainIdentValid", realIdentValid(args.get("objectType"), args.get("ident")));
	}

	static void types() {
		for (var o : OBJECTS)
			for (var target : OBJECTS)
				for (var mode : ROUTERS.keySet())
					for (boolean inherited : List.of(false, true))
						run("types", o.type() + "->" + target.type() + (inherited ? ":history" : ":current"), mode,
								inherited ? question(o) : "", inherited ? "那它被谁引用了" : question(o), "object.related",
								Map.of("objectType", target.type(), "ident", o.ident()),
								o.type().equals(target.type()));
	}

	static List<String> forms(ObjectCase o) {
		return List.of(question(o), "查询" + o.label() + "：" + o.ident() + " 被谁引用了",
				"查询" + o.label() + " " + (char) 34 + o.ident() + (char) 34 + " 被谁引用了",
				"查询" + o.label() + "“" + o.ident() + "”被谁引用了", "查询" + o.label() + "编号为 " + o.ident() + " 的引用关系",
				"查询" + o.label() + " ID=" + o.ident() + " 的引用关系", o.ident() + " 这个" + o.label() + "被谁引用了");
	}

	static void forms() {
		for (var o : OBJECTS) {
			int idx = 0;
			for (var q : forms(o)) {
				String name = o.type() + ":form" + (idx++);
				for (var mode : ROUTERS.keySet()) {
					run("forms", name + ":good", mode, "", q, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
					run("forms", name + ":wrong-type", mode, "", q, "object.related",
							Map.of("objectType", wrongType(o), "ident", o.ident()), false);
					run("forms", name + ":followup", mode, q, "那它被谁引用了", "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
				}
			}
		}
	}

	static void cardinality() {
		var inputs = new ArrayList<>(OBJECTS);
		inputs.add(new ObjectCase("recipe", "机台配方", "RCP_A", "RCP_B"));
		for (var o : inputs) {
			var questions = List.of("查询" + o.label() + " " + o.ident() + " 和" + o.label() + " " + o.second() + " 的详情",
					"查询" + o.label() + " " + o.ident() + " 和 " + o.second() + " 的详情",
					"查询" + o.label() + " " + o.ident() + "、" + o.second() + " 的详情",
					"比较" + o.label() + " " + o.ident() + " 与 " + o.second() + " 的主数据");
			int i = 0;
			for (String q : questions) {
				String n = o.type() + ":" + o.ident() + ":list" + (i++);
				for (var mode : ROUTERS.keySet()) {
					run("cardinality", n + ":current", mode, "", q, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), false);
					run("cardinality", n + ":history", mode, q, "那它被谁引用了", "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), false);
				}
			}
		}
	}

	static void scope() {
		for (var mode : ROUTERS.keySet()) {
			for (var args : List.of(Map.<String, String>of(), Map.of("ident", ""))) {
				run("scope", "latest-explicit-filter-omitted", mode, "", "查询流程 FLOW_A 的最新版本", "flow.latest", args,
						false);
				run("scope", "latest-inherited-filter-omitted", mode, "查询流程 FLOW_A 的最新版本", "那它的最新版本呢", "flow.latest",
						args, false);
				run("scope", "latest-global-control", mode, "", "查询最新版流程", "flow.latest", args, true);
			}
			run("scope", "latest-correct-filter", mode, "", "查询流程 FLOW_A 的最新版本", "flow.latest",
					Map.of("ident", "FLOW_A"), true);
			run("scope", "latest-correct-inherited-filter", mode, "查询流程 FLOW_A 的最新版本", "那它的最新版本呢", "flow.latest",
					Map.of("ident", "FLOW_A"), true);
			run("scope", "specific-equipment-downgraded-to-list", mode, "", "查询设备 EQ_A 的主数据", "equipment.list",
					Map.of(), false);
			run("scope", "specific-flow-downgraded-to-global-latest", mode, "", "查询流程 FLOW_A.0 的部署状态", "flow.latest",
					Map.of(), false);
			run("scope", "equipment-global-control", mode, "", "查询设备列表", "equipment.list", Map.of(), true);
			run("scope", "missing-required-ident-control", mode, "", "查询设备 EQ_A 的主数据", "equipment.master", Map.of(),
					false);
		}
	}

	static void syntax() {
		var recipes = List.of("RCP_A", "Default.RCP_A", "NS.RCP_A", "NS.RCP_A.0");
		for (String ident : recipes)
			for (var mode : ROUTERS.keySet()) {
				String q = "查询机台配方 " + ident + " 被谁引用了";
				run("syntax", "recipe-legal-current:" + ident, mode, "", q, "object.related",
						Map.of("objectType", "recipe", "ident", ident), true);
				run("syntax", "recipe-legal-history:" + ident, mode, q, "那它被谁引用了", "object.related",
						Map.of("objectType", "recipe", "ident", ident), true);
			}
		for (var mode : ROUTERS.keySet()) {
			run("syntax", "uncued-process-control", mode, "", "P1 以前还有哪些版本？", "flow.versions", Map.of("ident", "P1"),
					true);
			run("syntax", "unknown-ident-control", mode, "", "查询设备 EQ_A 的主数据", "equipment.master",
					Map.of("ident", "OTHER"), false);
			run("syntax", "new-equipment-control", mode, "查询步骤 STEP_A.0 的主数据", "查询设备 EQ_A 的主数据", "equipment.master",
					Map.of("ident", "EQ_A"), true);
			run("syntax", "stale-ident-control", mode, "查询步骤 STEP_A.0 的主数据", "查询设备 EQ_A 的主数据", "step.master",
					Map.of("ident", "STEP_A.0"), false);
			run("syntax", "format-hijack-control", mode, "", "查询设备 EQ_A 的主数据，用 UTF-8 输出", "equipment.master",
					Map.of("ident", "UTF-8"), false);
			run("syntax", "quantity-hijack-control", mode, "查询设备 EQ_A 的主数据", "那它的主数据呢，最多 10 条", "equipment.master",
					Map.of("ident", "10"), false);
		}
	}

	static void domainValidation() {
		for (var mode : ROUTERS.keySet())
			for (String[] c : List.of(new String[] { "equipment", "EQ_A.0", "查询设备 EQ_A.0 被谁引用了" },
					new String[] { "recipe", "RCP_A.0", "查询机台配方 RCP_A.0 被谁引用了" },
					new String[] { "lrcp", "LRCP_A.7", "查询逻辑配方 LRCP_A.7 被谁引用了" },
					new String[] { "edc_plan", "PLAN_A.0", "查询 EDC Plan PLAN_A.0 被谁引用了" })) {
				var builder = RestClient.builder().baseUrl("http://audit.invalid");
				var server = MockRestServiceServer.bindTo(builder).build();
				var httpCalls = new AtomicInteger();
				builder.requestInterceptor((request, body, execution) -> {
					httpCalls.incrementAndGet();
					return execution.execute(request, body);
				});
				var queries = new MdsQueries(builder.build(), false);
				var assembly = MdsCapabilityCatalog.assemble(queries);
				var issued = new AtomicInteger();
				var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(), ROUTERS.get(mode),
						(catalog, q, h) -> new MdsBusinessQuery.Proposal("object.related",
								Map.of("objectType", c[0], "ident", c[1])),
						null);
				String actual;
				try {
					business.run(c[2], () -> {
						issued.incrementAndGet();
						return "audit-token";
					});
					actual = "EXECUTED";
				}
				catch (MdsBusinessQuery.Notice e) {
					actual = e.code();
				}
				catch (Throwable e) {
					actual = "ERROR:" + e.getClass().getSimpleName();
				}
				var r = row("domainValidation", c[0] + ":" + c[1], "REJECT_BEFORE_CREDENTIAL", actual,
						actual.equals("QUERY_CLARIFY") && issued.get() == 0 && httpCalls.get() == 0);
				r.put("mode", mode);
				r.put("question", c[2]);
				r.put("credentials", issued.get());
				r.put("mockHttpCalls", httpCalls.get());
				server.verify();
			}
	}

	static void framework() {
		var a = new BusinessQueryCatalog.CapabilityDescription("current.cap", "alpha", List.of(), List.of());
		var b = new BusinessQueryCatalog.CapabilityDescription("history.cap", "beta", List.of(), List.of());
		var c = new BusinessQueryCatalog.CapabilityDescription("other.cap", "epsilon", List.of(), List.of());
		var selector = new LexicalCapabilityCandidateSelector(0.10);
		var descriptions = List.of(a, b, c);
		var q = "alpha noise1 noise2 noise3 noise4 noise5 noise6 noise7";
		for (boolean history : List.of(false, true)) {
			var request = history ? SelectionRequest.followUp(q, List.of("beta"), 1)
					: SelectionRequest.standalone(q, 1);
			var ids = selector.select(request, descriptions).candidateIds();
			var r = row("framework", "direct-match-priority:" + history, "[current.cap]", ids.toString(),
					ids.equals(List.of("current.cap")));
			r.put("historyAssist", history);
			r.put("query", q);
		}
		for (var kind : List.of("enum", "length", "pattern")) {
			BusinessQueryCatalog.ParameterSchema schema = switch (kind) {
				case "enum" -> BusinessQueryCatalog.ParameterSchema.stringEnum(List.of("OK"));
				case "length" -> BusinessQueryCatalog.ParameterSchema.string(null, 1, 2);
				default -> BusinessQueryCatalog.ParameterSchema.string("^[A-Z]+$", 1, 10);
			};
			var issued = new AtomicInteger();
			var invoked = new AtomicInteger();
			var param = new BusinessQueryCatalog.Parameter("ident", "audit identifier", true, Pattern.compile(".*"),
					schema);
			var catalog = new BusinessQueryCatalog<String>(List.of(BusinessQueryCatalog.Capability
				.singleParameter("audit.read", "audit", param, List.of(), (credential, value) -> {
					invoked.incrementAndGet();
					return new AgentQueryResult<>(0, List.of(), "audit", "audit.read", "table");
				})));
			var rendered = new CapabilityPromptRenderer().renderFull(catalog.descriptions(), String::length, 10000);
			String actual;
			try {
				catalog.plannerExecutor()
					.execute(new BusinessQueryCatalog.Plan("audit.read", Map.of("ident", "bad")), rendered, () -> {
						issued.incrementAndGet();
						return "audit-token";
					});
				actual = "EXECUTED";
			}
			catch (BusinessQueryCatalog.InvalidPlan e) {
				actual = e.code();
			}
			var r = row("framework", "schema-" + kind, "REJECT_BEFORE_CREDENTIAL", actual,
					!actual.equals("EXECUTED") && issued.get() == 0 && invoked.get() == 0);
			r.put("credentials", issued.get());
			r.put("handlerCalls", invoked.get());
		}
		var renderer = new CapabilityPromptRenderer();
		for (int budget : List.of(1, 10, 50, 100, 300)) {
			for (var mode : List.of(CapabilityRoutingMode.FULL, CapabilityRoutingMode.LEXICAL,
					CapabilityRoutingMode.AUTO)) {
				var router = new CapabilityRouter(new CapabilityRouter.CapabilityRoutingPolicy(mode, 2, budget),
						selector, renderer, String::length);
				boolean pass;
				String actual;
				try {
					var outcome = router.route(SelectionRequest.standalone("alpha", 2), descriptions);
					pass = outcome.selection().candidateIds().equals(outcome.rendered().includedIds())
							&& outcome.rendered().estimatedTokens() <= budget;
					actual = outcome.selection().status() + ":" + outcome.selection().effectiveMode() + ":"
							+ outcome.selection().candidateIds();
					if (mode == CapabilityRoutingMode.FULL)
						pass &= outcome.rendered().includedIds().size() == descriptions.size();
				}
				catch (CapabilityPromptRenderer.BudgetExceededException e) {
					pass = mode == CapabilityRoutingMode.FULL;
					actual = "BUDGET_REJECTED";
				}
				row("framework", "budget:" + mode + ":" + budget, "CONSISTENT_OR_EXPLICIT_FULL_REJECTION", actual,
						pass);
			}
		}
		var issued = new AtomicInteger();
		var invoked = new AtomicInteger();
		var parameter = new BusinessQueryCatalog.Parameter("ident", "identifier", true, Pattern.compile("[A-Z]+"));
		var catalog = new BusinessQueryCatalog<String>(List.of(BusinessQueryCatalog.Capability
			.singleParameter("allowed", "audit", parameter, List.of(), (credential, value) -> {
				invoked.incrementAndGet();
				return new AgentQueryResult<>(0, List.of(), "audit", "allowed", "table");
			})));
		var all = renderer.renderFull(catalog.descriptions(), String::length, 10000);
		for (String[] test : List.of(new String[] { "unknown", "x" }, new String[] { "allowed", "x" },
				new String[] { "allowed", "" })) {
			String actual;
			try {
				catalog.plannerExecutor()
					.execute(new BusinessQueryCatalog.Plan(test[0], Map.of("ident", test[1])), all, () -> {
						issued.incrementAndGet();
						return "audit-token";
					});
				actual = "EXECUTED";
			}
			catch (BusinessQueryCatalog.InvalidPlan e) {
				actual = e.code();
			}
			row("framework", "scope/schema-before-credential:" + Arrays.toString(test), "REJECT_BEFORE_CREDENTIAL",
					actual, !actual.equals("EXECUTED") && issued.get() == 0 && invoked.get() == 0);
		}
	}

	static void scopeHttp() {
		for (var mode : ROUTERS.keySet())
			for (boolean inherited : List.of(false, true))
				for (String planIdent : List.of("<omitted>", "", "FLOW_A")) {
					var builder = RestClient.builder().baseUrl("http://mds.test");
					var server = MockRestServiceServer.bindTo(builder).build();
					var issued = new AtomicInteger();
					var http = new AtomicInteger();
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
					var arguments = planIdent.equals("<omitted>") ? Map.<String, String>of()
							: Map.of("ident", planIdent);
					var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(),
							ROUTERS.get(mode),
							(catalog, q, h) -> new MdsBusinessQuery.Proposal("flow.latest", arguments), null);
					String actual;
					int total = 0;
					boolean pass;
					try {
						var result = business.run(inherited ? "那它的最新版本呢" : "查询流程 FLOW_A 的最新版本", () -> {
							issued.incrementAndGet();
							return "audit-token";
						}, history(inherited ? "查询流程 FLOW_A 的最新版本" : ""));
						var ids = result.data().rows().stream().map(v -> ((MdsQueries.Flow) v).ident()).toList();
						actual = ids.toString();
						total = result.data().total();
						pass = ids.equals(List.of("FLOW_A.1")) && total == 1 && issued.get() == 1 && http.get() == 1;
					}
					catch (MdsBusinessQuery.Notice notice) {
						actual = notice.code();
						pass = !planIdent.equals("FLOW_A")
								&& List.of("QUERY_CLARIFY", "QUERY_UNSUPPORTED").contains(actual) && issued.get() == 0
								&& http.get() == 0;
					}
					var r = row("scopeHttp", mode + ":" + inherited + ":" + planIdent,
							planIdent.equals("FLOW_A") ? "ONLY_FLOW_A" : "ONLY_FLOW_A_OR_REJECT", actual, pass);
					r.put("mode", mode);
					r.put("inherited", inherited);
					r.put("arguments", arguments);
					r.put("credentials", issued.get());
					r.put("mockHttpCalls", http.get());
					r.put("total", total);
					server.verify();
				}
	}

	static Map<String, String> validArgs(BusinessQueryCatalog.CapabilityDescription d) {
		var args = new LinkedHashMap<String, String>();
		for (var p : d.parameters()) {
			String value = p.name().equals("objectType") ? "equipment"
					: p.description().contains("ID.版本号") ? "OBJ_A.0" : "OBJ_A";
			args.put(p.name(), value);
		}
		return args;
	}

	static void capabilityBoundary() {
		var renderer = new CapabilityPromptRenderer();
		var all = renderer.renderFull(ASSEMBLY.metadata().descriptions(), String::length, 100000);
		for (var d : ASSEMBLY.metadata().descriptions())
			for (String kind : List.of("valid", "missing", "invalid", "extra", "outsideScope")) {
				currentCapability = d.id();
				clearInvocations(QUERIES);
				var issued = new AtomicInteger();
				var arguments = new LinkedHashMap<>(validArgs(d));
				boolean expectedExecute = kind.equals("valid") || (kind.equals("missing")
						&& d.parameters().stream().noneMatch(BusinessQueryCatalog.ParameterDescription::required));
				if (kind.equals("missing"))
					arguments.clear();
				if (kind.equals("invalid")) {
					if (d.parameters().isEmpty())
						arguments.put("unexpected", "bad@");
					else
						arguments.put(d.parameters().getFirst().name(), "bad@");
				}
				if (kind.equals("extra"))
					arguments.put("unexpected", "x");
				String actual;
				try {
					ASSEMBLY.plannerExecutor()
						.execute(new BusinessQueryCatalog.Plan(d.id(), arguments),
								kind.equals("outsideScope") ? renderer.renderEmpty() : all, () -> {
									issued.incrementAndGet();
									return "audit-token";
								});
					actual = "EXECUTED";
				}
				catch (BusinessQueryCatalog.InvalidPlan e) {
					actual = e.code();
				}
				catch (Throwable e) {
					actual = "ERROR:" + e.getClass().getSimpleName();
				}
				int calls = mockingDetails(QUERIES).getInvocations().size();
				var r = row("capabilityBoundary", d.id() + ":" + kind,
						expectedExecute ? "EXECUTE_ONCE" : "REJECT_BEFORE_CREDENTIAL", actual,
						expectedExecute ? actual.equals("EXECUTED") && issued.get() == 1 && calls == 1
								: !actual.equals("EXECUTED") && !actual.startsWith("ERROR:") && issued.get() == 0
										&& calls == 0);
				r.put("arguments", arguments);
				r.put("credentials", issued.get());
				r.put("mockCalls", calls);
			}
	}

	static void stateMatrix() {
		var reasons = new ArrayList<FallbackReason>();
		reasons.add(null);
		reasons.addAll(Arrays.asList(FallbackReason.values()));
		for (var status : SelectionStatus.values())
			for (var configured : CapabilityRoutingMode.values())
				for (var effective : CapabilityRoutingMode.values())
					for (var reason : reasons)
						for (boolean hasIds : List.of(false, true)) {
							boolean matched = status == SelectionStatus.MATCHED
									|| status == SelectionStatus.DEGRADED_MATCH;
							boolean degraded = status == SelectionStatus.DEGRADED_MATCH
									|| status == SelectionStatus.DEGRADED_NO_MATCH;
							boolean expected = hasIds == matched && effective != CapabilityRoutingMode.AUTO
									&& (degraded
											? configured == CapabilityRoutingMode.HYBRID
													&& effective == CapabilityRoutingMode.LEXICAL && reason != null
											: reason == null && (configured == CapabilityRoutingMode.AUTO
													? (effective == CapabilityRoutingMode.FULL
															|| effective == CapabilityRoutingMode.LEXICAL)
													: effective == configured));
							boolean accepted;
							try {
								new SelectionResult(status, hasIds ? List.of("a") : List.of(), configured, effective,
										reason);
								accepted = true;
							}
							catch (IllegalArgumentException e) {
								accepted = false;
							}
							row("stateMatrix",
									status + ":" + configured + ":" + effective + ":" + reason + ":" + hasIds,
									expected ? "ACCEPT" : "REJECT", accepted ? "ACCEPT" : "REJECT",
									accepted == expected);
						}
		var renderer = new CapabilityPromptRenderer();
		var descriptions = List.of(new BusinessQueryCatalog.CapabilityDescription("a", "alpha", List.of(), List.of()),
				new BusinessQueryCatalog.CapabilityDescription("b", "beta", List.of(), List.of()));
		var rendered = renderer.renderSubset(descriptions, List.of("missing", "a", "a", "b"), String::length, 1000);
		row("stateMatrix", "renderer-unknown-duplicate", "[a,b]", rendered.includedIds().toString(),
				rendered.includedIds().equals(List.of("a", "b")));
		for (var mode : List.of(CapabilityRoutingMode.AUTO, CapabilityRoutingMode.FULL,
				CapabilityRoutingMode.LEXICAL)) {
			var router = new CapabilityRouter(new CapabilityRouter.CapabilityRoutingPolicy(mode, 2, 1000),
					new LexicalCapabilityCandidateSelector(.1), renderer, String::length);
			var out = router.route(SelectionRequest.standalone("alpha", 2), List.of());
			row("stateMatrix", "empty-catalog:" + mode, "NO_MATCH_EMPTY", out.selection().status().toString(),
					out.selection().status() == SelectionStatus.NO_MATCH && out.rendered().includedIds().isEmpty());
		}
		boolean rejected = false;
		try {
			renderer.renderFull(descriptions, s -> -1, 1000);
		}
		catch (IllegalStateException e) {
			rejected = true;
		}
		row("stateMatrix", "negative-estimator", "REJECT", Boolean.toString(rejected), rejected);
		var mutable = new ArrayList<String>(List.of("a"));
		var selection = new SelectionResult(SelectionStatus.MATCHED, mutable, CapabilityRoutingMode.FULL,
				CapabilityRoutingMode.FULL, null);
		mutable.add("b");
		boolean immutable = false;
		try {
			selection.candidateIds().add("c");
		}
		catch (UnsupportedOperationException e) {
			immutable = true;
		}
		row("stateMatrix", "selection-copy-immutable", "[a] immutable", selection.candidateIds().toString(),
				immutable && selection.candidateIds().equals(List.of("a")));
	}

	public static void main(String[] args) throws Exception {
		String family = args[0];
		switch (family) {
			case "types" -> types();
			case "forms" -> forms();
			case "cardinality" -> cardinality();
			case "scope" -> scope();
			case "syntax" -> syntax();
			case "domainValidation" -> domainValidation();
			case "framework" -> framework();
			case "scopeHttp" -> scopeHttp();
			case "capabilityBoundary" -> capabilityBoundary();
			case "stateMatrix" -> stateMatrix();
			default -> throw new IllegalArgumentException(family);
		}
		long failed = ROWS.stream().filter(r -> Boolean.FALSE.equals(r.get("pass"))).count();
		var report = new LinkedHashMap<String, Object>();
		report.put("family", family);
		report.put("cases", ROWS.size());
		report.put("passed", ROWS.size() - failed);
		report.put("failed", failed);
		report.put("modelCalls", 0);
		report.put("realMdsHttpCalls", 0);
		report.put("rows", ROWS);
		Files.writeString(Path.of(args[1]), JsonMapper.builder().build().writeValueAsString(report) + "\n");
		System.out.println("AUDIT family=" + family + " cases=" + ROWS.size() + " pass=" + (ROWS.size() - failed)
				+ " fail=" + failed);
		if (failed > 0)
			System.exit(1);
	}

}
