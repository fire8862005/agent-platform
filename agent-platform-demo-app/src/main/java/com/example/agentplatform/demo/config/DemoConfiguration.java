package com.example.agentplatform.demo.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 演示应用的 Web 配置。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DemoWebProperties.class)
public class DemoConfiguration {

}
