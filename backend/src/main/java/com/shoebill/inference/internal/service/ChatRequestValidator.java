package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.BizException;
import org.springframework.stereotype.Component;

/**
 * 聊天补全请求体的基础参数校验器。
 * 校验 JSON 结构、必填的 model/messages 字段、stream 类型、消息文本总长度上限（200 万字符）
 * 以及 max_tokens 取值范围（1～128000）；任一约束不满足即抛出 400 业务异常。
 */
@Component
public class ChatRequestValidator {

    private static final int MAX_TOTAL_CHARS = 2_000_000;
    private static final int MAX_OUTPUT_TOKENS_CEIL = 128_000;

    public void validate(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Request body must be a JSON object.");
        }
        JsonNode modelNode = root.get("model");
        if (modelNode == null || !modelNode.isTextual() || modelNode.asText().isBlank()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'model' must be a non-empty string.");
        }
        JsonNode messagesNode = root.get("messages");
        if (messagesNode == null || !messagesNode.isArray() || messagesNode.isEmpty()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'messages' must be a non-empty array.");
        }
        long totalChars = 0L;
        for (JsonNode msg : messagesNode) {
            if (!msg.isObject()) {
                throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Each message entry must be an object.");
            }
            JsonNode content = msg.get("content");
            if (content != null && content.isTextual()) {
                totalChars += content.asText().length();
                if (totalChars > MAX_TOTAL_CHARS) {
                    throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Total message characters exceed hard limit.");
                }
            }
        }
        JsonNode streamNode = root.get("stream");
        if (streamNode != null && !streamNode.isBoolean()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'stream' must be boolean.");
        }
        JsonNode maxTokensNode = root.get("max_tokens");
        if (maxTokensNode != null && !maxTokensNode.isNull()) {
            if (!maxTokensNode.isIntegralNumber() || maxTokensNode.asLong() <= 0 || maxTokensNode.asLong() > MAX_OUTPUT_TOKENS_CEIL) {
                throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'max_tokens' must be a positive integer within limit.");
            }
        }
    }
}
