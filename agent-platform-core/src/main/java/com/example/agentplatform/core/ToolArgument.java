package com.example.agentplatform.core;

import java.util.Map;
import java.util.Objects;

/** 工具内的类型化参数键；同名参数在不同工具中可以有不同类型，不做全局注册。 */
public record ToolArgument<T>(String name, Class<T> type) {
    public ToolArgument {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("参数键名不能为空");
        }
        Objects.requireNonNull(type, "type");
    }

    public T required(Map<String, Object> arguments) {
        Object value = arguments == null ? null : arguments.get(name);
        if (!type.isInstance(value)) {
            throw new ToolRejectedException("参数 " + name + " 必须提供，类型为 " + type.getSimpleName());
        }
        return type.cast(value);
    }
}
