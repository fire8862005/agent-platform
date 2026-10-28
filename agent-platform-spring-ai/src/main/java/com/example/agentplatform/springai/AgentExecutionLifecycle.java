package com.example.agentplatform.springai;

/**
 * 可选的请求级执行扩展。工厂只创建对象，资源申请放在 onStart；即使启动失败也会 close。 回调串行执行，onResult
 * 在结果交付前调用，异常会使执行失败。原生流的每个元素都会触发 onResult。
 */
public interface AgentExecutionLifecycle<T> extends AutoCloseable {

    default void onStart(AgentRequestContext context) {
    }

    default void onResult(T result) {
    }

    default void onComplete() {
    }

    default void onError(Throwable error) {
    }

    default void onCancel() {
    }

    @Override
    default void close() {
    }

}
