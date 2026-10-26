package com.example.agentplatform.demo;

import com.example.agentplatform.core.*;
import com.example.agentplatform.sample.local.LocalCustomerTool;
import com.example.agentplatform.sample.local.LocalToolCatalog;
import com.example.agentplatform.sample.remote.RemoteCustomerClient;
import com.example.agentplatform.sample.remote.RemoteToolCatalog;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.beans.factory.annotation.Qualifier;

@RestController
@RequestMapping("/api/tools")
public class ToolDemoController {

    private final ToolExecutionGateway gateway;

    private final LocalCustomerTool local;

    private final RemoteCustomerClient remote;

    private final ToolDefinition localDefinition;

    private final ToolDefinition remoteDefinition;

    public ToolDemoController(ToolExecutionGateway gateway, LocalCustomerTool local, RemoteCustomerClient remote,
            @Qualifier("localCustomerDefinition") ToolDefinition localDefinition,
            @Qualifier("remoteCustomerDefinition") ToolDefinition remoteDefinition) {
        this.gateway = gateway;
        this.local = local;
        this.remote = remote;
        this.localDefinition = localDefinition;
        this.remoteDefinition = remoteDefinition;
    }

    @GetMapping("/local-customer/{id}")
    public ToolEvidence local(@PathVariable String id) {
        var trace = new EvidenceTrace();
        return gateway.execute(localDefinition,
                (args, ctx) -> local.queryCustomer(LocalToolCatalog.CUSTOMER_ID.required(args)),
                Map.of(LocalToolCatalog.CUSTOMER_ID.name(), id), DemoIdentity.CONTEXT, trace);
    }

    @GetMapping("/remote-customer/{id}")
    public ToolEvidence remote(@PathVariable String id) {
        var trace = new EvidenceTrace();
        return gateway.execute(remoteDefinition,
                (args, ctx) -> remote.query(RemoteToolCatalog.CUSTOMER_ID.required(args)),
                Map.of(RemoteToolCatalog.CUSTOMER_ID.name(), id), DemoIdentity.CONTEXT, trace);
    }

}
