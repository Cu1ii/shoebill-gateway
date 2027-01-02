package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.BizException;
import org.springframework.stereotype.Component;

/**
 * {@code POST /v1/systemone} 手写请求校验器（禁止使用 Bean Validation 注解）。
 */
@Component
public class SystemOneRequestValidator {

    public void validate(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Request body must be a JSON object.");
        }
        JsonNode streamNode = root.get("stream");
        if (streamNode != null && !streamNode.isNull()) {
            if (!streamNode.isBoolean()) {
                throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'stream' must be boolean.");
            }
            if (streamNode.asBoolean()) {
                throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST,
                        "System One endpoint does not support streaming.");
            }
        }
        JsonNode modelNode = root.get("model");
        if (modelNode == null || !modelNode.isTextual() || modelNode.asText().isBlank()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST, "Field 'model' must be a non-empty string.");
        }
        JsonNode stateNode = root.get("state");
        if (stateNode == null || stateNode.isNull()
                || !(stateNode.isTextual() || stateNode.isObject() || stateNode.isArray())) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST,
                    "Field 'state' is required and must be a string, object, or array.");
        }
        JsonNode questionsNode = root.get("questions");
        if (questionsNode == null || !questionsNode.isObject() || questionsNode.isEmpty()) {
            throw new BizException(400, GatewayErrorCodes.INVALID_REQUEST,
                    "Field 'questions' is required and must be a non-empty object.");
        }
    }
}
