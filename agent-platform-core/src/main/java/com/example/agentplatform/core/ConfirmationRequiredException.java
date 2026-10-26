package com.example.agentplatform.core;

public class ConfirmationRequiredException extends RuntimeException {

    public ConfirmationRequiredException(String tool) {
        super("工具需要用户确认: " + tool);
    }

}
