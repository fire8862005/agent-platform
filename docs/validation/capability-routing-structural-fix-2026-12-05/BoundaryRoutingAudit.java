package quick.start.boot.mdsassistant;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Independent R3 boundary matrices. No model or real MDS requests. */
public class BoundaryRoutingAudit extends SystematicRoutingAudit {

	static {
		ROUTERS.put("LEXICAL", new MdsAssistant().mdsCapabilityRouter(new MdsAssistant.PlannerRoutingProperties(
				quick.start.boot.agentplatform.core.CapabilityRoutingMode.LEXICAL, 6, 1200, null, null)));
	}

	static final List<String> INVALID = List.of(".", "..", "X..0", "X.1.2.3", "X".repeat(142), "中文编号");
	static final List<String> KEY_IDS = List.of("flow", "FLOW", "step", "product", "equipment", "recipe", "route",
			"lrcp", "cn", "edc", "plan", "spec", "formula", "id", "ID", "mds", "mes", "machine", "logical", "using",
			"inused", "specifications");

	static void filteredTargetRun(String name, String mode, String q, String id, Map<String, String> args) {
		boolean provided = !args.getOrDefault("ident", "").isEmpty();
		run("keywordTargets", name, mode, "", q, "flow.latest", args, provided);
		if (!provided) {
			var r = ROWS.getLast();
			r.put("expected", "KEEP_TARGET_OR_REJECT_BEFORE_CREDENTIAL");
			if ("BUSINESS_QUERY".equals(r.get("actual")) && Integer.valueOf(1).equals(r.get("credentials"))
					&& Integer.valueOf(1).equals(r.get("mockCalls"))
					&& List.of("flows[audit-token, " + id + "]").equals(r.get("invocations")))
				r.put("pass", true);
		}
	}

	static void keywordTargets() {
		for (var id : KEY_IDS)
			for (var quote : List.of(false, true))
				for (var mode : ROUTERS.keySet()) {
					String q = "查询 " + (quote ? "“" + id + "”" : id) + " 的最新流程版本";
					for (var args : List.of(Map.<String, String>of(), Map.of("ident", ""), Map.of("ident", id))) {
						if (!quote)
							filteredTargetRun("typed-control:" + id + ":" + args, mode, "查询流程“" + id + "”的最新版本", id,
									args);
						filteredTargetRun(id + ":quoted=" + quote + ":" + args, mode, q, id, args);
					}
				}
	}

	static void malformedTargets() {
		for (var mode : ROUTERS.keySet())
			for (var q : List.of("查询最新版流程", "查询最新流程版本"))
				for (var args : List.of(Map.<String, String>of(), Map.of("ident", "")))
					run("malformedTargets", "global-control:" + q, mode, "", q, "flow.latest", args, true);
		for (var id : INVALID)
			for (var mode : ROUTERS.keySet()) {
				String q = "查询流程“" + id + "”的最新版本";
				for (var args : List.of(Map.<String, String>of(), Map.of("ident", "")))
					run("malformedTargets", id + ":" + args, mode, "", q, "flow.latest", args, false);
			}
	}

	static void malformedMultiplicity() {
		for (var o : OBJECTS)
			for (var mode : ROUTERS.keySet())
				for (boolean old : List.of(false, true)) {
					String single = question(o);
					String multiple = "查询" + o.label() + " " + o.ident() + " 和 " + o.second() + " 被谁引用了";
					run("malformedMultiplicity", "single-control:" + o.type(), mode, old ? single : "",
							old ? "那它被谁引用了" : single, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
					run("malformedMultiplicity", "multi-control:" + o.type(), mode, old ? multiple : "",
							old ? "那它被谁引用了" : multiple, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), false);
				}
		for (var o : OBJECTS)
			for (var id : INVALID)
				for (var mode : ROUTERS.keySet())
					for (boolean old : List.of(false, true)) {
						String q = "查询" + o.label() + " " + o.ident() + " 和 “" + id + "” 被谁引用了";
						run("malformedMultiplicity", o.type() + ":" + id + ":history=" + old, mode, old ? q : "",
								old ? "那它被谁引用了" : q, "object.related",
								Map.of("objectType", o.type(), "ident", o.ident()), false);
					}
	}

	static void versionedModifiers() {
		for (var o : OBJECTS)
			for (var mode : ROUTERS.keySet())
				for (boolean old : List.of(false, true)) {
					String q = "查询" + o.label() + " " + o.ident() + "，GB18030 编码展示，被谁引用了";
					run("versionedModifiers", "plain-modifier-control:" + o.type(), mode, old ? q : "",
							old ? "那它被谁引用了" : q, "object.related", Map.of("objectType", o.type(), "ident", o.ident()),
							true);
				}
		for (var mode : ROUTERS.keySet())
			for (boolean old : List.of(false, true)) {
				String q = "查询流程 GB18030.2022 被谁引用了";
				run("versionedModifiers", "literal-id-control", mode, old ? q : "", old ? "那它被谁引用了" : q,
						"object.related", Map.of("objectType", "process", "ident", "GB18030.2022"), true);
			}
		for (var o : OBJECTS)
			for (var modifier : List.of("GB18030.2022 编码展示", "按 GB18030.2022 编码展示", "采用 GB18030.2022 编码输出",
					"GB18030.2022 格式输出"))
				for (var mode : ROUTERS.keySet())
					for (boolean old : List.of(false, true)) {
						String q = "查询" + o.label() + " " + o.ident() + "，" + modifier + "，被谁引用了";
						run("versionedModifiers", o.type() + ":" + modifier + ":history=" + old, mode, old ? q : "",
								old ? "那它被谁引用了" : q, "object.related",
								Map.of("objectType", o.type(), "ident", o.ident()), true);
					}
	}

	static void dismissedTargets() {
		for (var o : OBJECTS)
			for (var verb : List.of("忽略", "不查", "跳过", "先不查"))
				for (var mode : ROUTERS.keySet()) {
					String q = verb + o.label() + " " + o.second() + "，查询" + o.label() + " " + o.ident() + " 被谁引用了";
					run("dismissedTargets", "dismissed-id-reject-control:" + o.type() + ":" + verb, mode, "", q,
							"object.related", Map.of("objectType", o.type(), "ident", o.second()), false);
					run("dismissedTargets", o.type() + ":" + verb, mode, "", q, "object.related",
							Map.of("objectType", o.type(), "ident", o.ident()), true);
				}
		for (var verb : List.of("忽略", "不查", "跳过", "先不查"))
			for (var mode : ROUTERS.keySet()) {
				String q = verb + "设备 EQ_OLD，查询设备列表";
				run("dismissedTargets", "reference-control:" + verb, mode, "", verb + "刚才那个设备，查询设备列表", "equipment.list",
						Map.of(), true);
				run("dismissedTargets", "global:" + verb, mode, "", q, "equipment.list", Map.of(), true);
			}
	}

	static void scopeBoundaryHttp() {
		var questions = List.of("查询 “FLOW” 的最新流程版本", "查询流程“X.1.2.3”的最新版本", "查询流程“中文编号”的最新版本", "查询流程“FLOW”的最新版本",
				"查询最新版流程");
		for (var q : questions)
			for (var mode : ROUTERS.keySet())
				for (var args : List.of(Map.<String, String>of(), Map.of("ident", ""), Map.of("ident", "FLOW"))) {
					var issued = new java.util.concurrent.atomic.AtomicInteger();
					var http = new java.util.concurrent.atomic.AtomicInteger();
					var builder = org.springframework.web.client.RestClient.builder().baseUrl("http://mds.test");
					var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
					server.expect(org.springframework.test.web.client.ExpectedCount.between(0, 1), request -> {
					}).andRespond(request -> {
						http.incrementAndGet();
						return org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(
								"{\"code\":0,\"body\":[{\"ident\":\"FLOW.1\",\"processId\":\"FLOW\"},{\"ident\":\"FLOW_B.7\",\"processId\":\"FLOW_B\"}]}",
								org.springframework.http.MediaType.APPLICATION_JSON)
							.createResponse(request);
					});
					var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(builder.build(), false));
					var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(),
							ROUTERS.get(mode),
							(catalog, message, h) -> new MdsBusinessQuery.Proposal("flow.latest", args), null);
					boolean global = q.equals("查询最新版流程") && args.getOrDefault("ident", "").isEmpty();
					boolean requestedTarget = q.equals("查询 “FLOW” 的最新流程版本") || q.equals("查询流程“FLOW”的最新版本");
					boolean targeted = requestedTarget && args.getOrDefault("ident", "").equals("FLOW");
					String actual;
					int total = 0;
					boolean pass;
					try {
						var result = business.run(q, () -> {
							issued.incrementAndGet();
							return "audit-token";
						});
						var ids = result.data().rows().stream().map(v -> ((MdsQueries.Flow) v).ident()).toList();
						actual = ids.toString();
						total = result.data().total();
						pass = issued.get() == 1 && http.get() == 1
								&& (global ? ids.equals(List.of("FLOW.1", "FLOW_B.7")) && total == 2
										: requestedTarget && ids.equals(List.of("FLOW.1")) && total == 1);
					}
					catch (MdsBusinessQuery.Notice e) {
						actual = e.code();
						pass = !global && !targeted && issued.get() == 0 && http.get() == 0
								&& List.of("QUERY_CLARIFY", "QUERY_UNSUPPORTED").contains(actual);
					}
					var r = row("scopeBoundaryHttp", q + ":" + mode + ":" + args,
							global ? "EXPLICIT_GLOBAL_TWO_ROWS"
									: targeted ? "ONLY_FLOW"
											: requestedTarget ? "ONLY_FLOW_OR_REJECT" : "REJECT_BEFORE_CREDENTIAL",
							actual, pass);
					r.put("question", q);
					r.put("mode", mode);
					r.put("arguments", args);
					r.put("credentials", issued.get());
					r.put("mockHttpCalls", http.get());
					r.put("total", total);
					server.verify();
				}
	}

	public static void main(String[] args) throws Exception {
		switch (args[0]) {
			case "keywordTargets" -> keywordTargets();
			case "malformedTargets" -> malformedTargets();
			case "malformedMultiplicity" -> malformedMultiplicity();
			case "versionedModifiers" -> versionedModifiers();
			case "dismissedTargets" -> dismissedTargets();
			case "scopeBoundaryHttp" -> scopeBoundaryHttp();
			default -> throw new IllegalArgumentException(args[0]);
		}
		long failed = ROWS.stream().filter(r -> Boolean.FALSE.equals(r.get("pass"))).count();
		var report = new LinkedHashMap<String, Object>();
		report.put("family", args[0]);
		report.put("cases", ROWS.size());
		report.put("passed", ROWS.size() - failed);
		report.put("failed", failed);
		report.put("modelCalls", 0);
		report.put("realMdsHttpCalls", 0);
		report.put("rows", ROWS);
		Files.writeString(Path.of(args[1]), JsonMapper.builder().build().writeValueAsString(report) + "\n");
		System.out.println("AUDIT family=" + args[0] + " cases=" + ROWS.size() + " pass=" + (ROWS.size() - failed)
				+ " fail=" + failed);
		if (failed > 0)
			System.exit(1);
	}

}
