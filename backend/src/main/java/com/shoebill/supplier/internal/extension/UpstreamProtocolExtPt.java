package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.util.List;

/**
 * 上游协议适配 COLA 扩展点。
 * <p>BizScenario 路由维度：bizId = {@code UpstreamProtocol} 名称
 * （OPENAI_CHAT、OPENAI_RESPONSES、CODEX_RESPONSES、SYSTEM_ONE）。
 * 负责上游 HTTP 请求报文构建、流式/非流式响应解析及上游错误分类。</p>
 */
public interface UpstreamProtocolExtPt extends ExtensionPointI {

    /**
     * 根据调用上下文构建发往上游的 HTTP 请求。
     */
    HttpRequest.Builder buildHttpRequest(UpstreamInvokeContext context);

    /**
     * 决定是否强制上游使用流式响应；默认沿用客户端流式诉求。
     */
    default boolean forceUpstreamStream(boolean clientStream) {
        return clientStream;
    }

    /**
     * 解析单条上游流式事件为网关统一响应列表，并推进解析状态。
     */
    List<SupplierResponse> parseStreamEvent(String eventName, String dataPayload, UpstreamParseState state);

    /**
     * 解析上游非流式完整响应体为网关统一响应列表。
     */
    List<SupplierResponse> parseFullBody(String body, UpstreamParseState state);

    /**
     * 将上游 HTTP 错误响应分类为统一的错误类别、影响范围与重试策略。
     */
    UpstreamErrorResult classifyError(int statusCode, HttpHeaders headers, String body);
}
