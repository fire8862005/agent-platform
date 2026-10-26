package com.example.agentplatform.demo;

import com.example.agentplatform.core.ToolInvocationContext;
import com.example.agentplatform.sample.local.LocalToolCatalog;
import com.example.agentplatform.sample.remote.RemoteToolCatalog;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 仅供演示的固定服务端身份；正式接入须替换为认证主体及其真实授权。 */
final class DemoIdentity {

    static final ToolInvocationContext CONTEXT = new ToolInvocationContext("demo-user", "demo-tenant", false,
            Stream.of(LocalToolCatalog.REQUIRED_PERMISSION, RemoteToolCatalog.REQUIRED_PERMISSION)
                .collect(Collectors.toUnmodifiableSet()));

    private DemoIdentity() {
    }

}
