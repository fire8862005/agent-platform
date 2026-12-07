package quick.start.boot.mdsassistant;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.*;
import org.springframework.test.web.client.*;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.*;
import static org.mockito.Mockito.*;
public class LivePlannerProbe {
 static final ObjectMapper JSON=new ObjectMapper();
 static final class RecordingModel implements ChatModel {
  final ChatModel delegate; ChatResponse response; Prompt prompt;
  RecordingModel(ChatModel d){delegate=d;}
  public ChatOptions getOptions(){return delegate.getOptions();}
  public ChatOptions getDefaultOptions(){return delegate.getDefaultOptions();}
  public ChatResponse call(Prompt p){prompt=p; response=delegate.call(p); return response;}
  void reset(){response=null;prompt=null;}
 }
 static Map<String,String> args(JsonNode n){var m=new TreeMap<String,String>(); n.properties().forEach(e->{if(!e.getValue().asText().isBlank())m.put(e.getKey(),e.getValue().asText());});return m;}
 public static void main(String[] argv)throws Exception {
  Path dir=Path.of(argv[0]); String modelName=argv.length>1?argv[1]:"qwen3:1.7b";
  var factory=new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()); factory.setReadTimeout(Duration.ofSeconds(85));
  var connector=new org.springframework.http.client.reactive.ReactorClientHttpConnector(reactor.netty.http.client.HttpClient.create().responseTimeout(Duration.ofSeconds(85)));
  var model=new RecordingModel(OllamaChatModel.builder().ollamaApi(OllamaApi.builder().baseUrl("http://127.0.0.1:11434").restClientBuilder(RestClient.builder().requestFactory(factory)).webClientBuilder(org.springframework.web.reactive.function.client.WebClient.builder().clientConnector(connector)).build()).options(OllamaChatOptions.builder().model(modelName).temperature(0.0).build()).build());
  var timeout=Duration.ofSeconds(90); var props=new AgentProperties(500,32000,"",timeout,timeout,timeout);
  var executor=new AgentRequestExecutor(r->List.of(),JSON,props,ObservationRegistry.NOOP);
  var app=new MdsAssistant(); var client=new AgentClientFactory(executor,props).create(app.mdsPlanner(ChatClient.builder(model),8192));
  var cases=JSON.readTree(Files.readString(dir.resolve(argv.length>2?argv[2]:"cases.json"))); int finalPass=0,planPass=0,count=0; var output=new ArrayList<Map<String,Object>>();
  String filter=System.getenv().getOrDefault("LIVE_CASE_IDS",""); String suffix=argv.length>3?argv[3]:"";
  Path resultPath=dir.resolve("results"+suffix+(filter.isBlank()?"":"-subset")+".jsonl"); Files.writeString(resultPath,"");
  for(var c:cases){if(!filter.isBlank()&&!Arrays.asList(filter.split(",")).contains(c.path("id").asText()))continue;
   model.reset(); var requests=new ArrayList<Map<String,Object>>(); var builder=RestClient.builder().baseUrl("http://mds-fixture.invalid");
   var server=MockRestServiceServer.bindTo(builder).build();
   server.expect(ExpectedCount.manyTimes(),request->{}).andRespond(request->{
    String path=request.getURI().getPath(); var body=JSON.readTree(((MockClientHttpRequest)request).getBodyAsString(StandardCharsets.UTF_8));
    var rec=new LinkedHashMap<String,Object>(); rec.put("path",path);rec.put("body",body);rec.put("permission",Objects.toString(request.getHeaders().getFirst("MPERM_OP_ID"),"")); requests.add(rec);
    String ident=body.path("ident").asText(""); Object response;
    if(path.endsWith("SvcGetObjectInfo")){
     if(path.contains("/EQ10/")&&ident.endsWith(".0"))ident=ident.substring(0,ident.length()-2);
     response=Map.of("ident",ident,"defaultProcessIdent","","dataItemList",List.of(),"specItemList",List.of(),"defaultSetList",List.of(),"specialSetList",List.of());
    }else if(path.endsWith("SvcRelatedObject"))response=Map.of("ident",ident,"inUsedRelatedReport",Map.of("relatedReportChildrenList",List.of()),"inUsedProductionRelatedReport",Map.of("relatedReportChildrenList",List.of()),"usingRelatedReport",Map.of("relatedReportChildrenList",List.of()),"usingProductionRelatedReport",Map.of("relatedReportChildrenList",List.of()));
    else if(path.equals(MdsQueries.DETAIL_SOURCE)||path.equals(MdsQueries.CPO_DETAIL_SOURCE))response=Map.of("ident",ident,"operationList",List.of());
    else if(path.equals(MdsQueries.SOURCE)||path.equals(MdsQueries.STEP_SOURCE)||path.equals(MdsQueries.EQUIPMENT_LIST_SOURCE)||path.equals(MdsQueries.CN_CONTENTS_SOURCE)||path.equals(MdsQueries.RECIPE_RESOLUTION_SOURCE)||path.equals(MdsQueries.FORMULA_SEARCH_SOURCE))response=List.of();
    else throw new AssertionError("Unexpected MDS fixture path "+path);
    var httpResponse=new MockClientHttpResponse(JSON.writeValueAsBytes(Map.of("code",0,"body",response)),HttpStatus.OK);httpResponse.getHeaders().setContentType(org.springframework.http.MediaType.APPLICATION_JSON);return httpResponse;
   });
   var queries=new MdsQueries(builder.build(),false); MdsBusinessQuery business;
   if(c.path("knowledge").asBoolean(false)){
    var qa=mock(MdsKnowledgeQa.class); when(qa.ask(any(),anyString(),anyList())).thenReturn(new MdsKnowledgeQa.Outcome.Refused("KNOWLEDGE_NO_EVIDENCE","isolated knowledge fixture"));
    @SuppressWarnings("unchecked") ObjectProvider<MdsKnowledgeQa> provider=mock(ObjectProvider.class); when(provider.getIfAvailable()).thenReturn(qa);business=app.businessQuery(queries,client,provider);
   }else business=app.businessQuery(queries,client);
   List<JdbcMdsConversationStore.Turn> history=c.has("historyQuestion")?List.of(new JdbcMdsConversationStore.Turn(c.path("historyQuestion").asText(),c.path("historyAnswer").asText(),Instant.EPOCH)):List.of();
   long start=System.nanoTime(); String outcome="",answer="",criterion="",error="";
   try{var reply=business.run(c.path("question").asText(),()->"synthetic-fixture-token",history,new MdsKnowledgeRetriever.Reader("synthetic-tenant","synthetic-user"));outcome=reply.data().capability();answer=reply.answer();criterion=reply.criterion();}
   catch(MdsBusinessQuery.Notice e){outcome=e.code();answer=e.getMessage();}
   catch(Throwable e){outcome="ERROR";error=e.toString();for(Throwable cause=e.getCause();cause!=null;cause=cause.getCause())error+=" | "+cause;}
   long ms=(System.nanoTime()-start)/1000000; var result=new LinkedHashMap<String,Object>(); result.put("id",c.path("id").asText());result.put("question",c.path("question").asText());result.put("expected",c);result.put("outcome",outcome);result.put("answer",answer);result.put("criterion",criterion);result.put("error",error);result.put("durationMs",ms);result.put("requests",requests);
   boolean route=false,params=false; String raw="";
   if(model.response!=null){raw=model.response.getResult().getOutput().getText(); var usage=model.response.getMetadata().getUsage();result.put("model",model.response.getMetadata().getModel());result.put("promptTokens",usage.getPromptTokens());result.put("completionTokens",usage.getCompletionTokens());result.put("finishReason",model.response.getResult().getMetadata().getFinishReason());try{var p=JSON.readTree(raw);route=p.path("intent").asText().equals(c.path("intent").asText())&&p.path("capability").asText().equals(c.path("capability").asText());params=args(p.path("arguments")).equals(args(c.path("arguments")));}catch(Exception invalid){result.put("rawParseError",invalid.toString());}}
   boolean plan=route&&params;boolean fin=outcome.equals(c.path("expectedOutcome").asText());result.put("raw",raw);result.put("routePass",route);result.put("parameterPass",params);result.put("planPass",plan);result.put("finalPass",fin);output.add(result);Files.writeString(resultPath,JSON.writeValueAsString(result)+"\n",StandardOpenOption.APPEND);count++;if(plan)planPass++;if(fin)finalPass++;
   System.out.println("LIVE_CASE id="+c.path("id").asText()+" plan="+plan+" final="+fin+" outcome="+outcome+" ms="+ms+" raw="+raw.replace('\n',' '));System.out.flush();
  }
  var summary=Map.of("model",modelName,"count",count,"planPass",planPass,"finalPass",finalPass,"results",resultPath.toString(),"time",Instant.now().toString());Files.writeString(dir.resolve("summary"+suffix+(filter.isBlank()?"":"-subset")+".json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(summary));System.out.println("LIVE_SUMMARY "+JSON.writeValueAsString(summary));System.exit(planPass==count&&finalPass==count?0:2);
 }
}
