package com.shoebill.inference.internal.service;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 首个有效生成 Token 判定器（SUB-001 5.4 / PRD 第 5 节）：
 * - 心跳、空内容帧、仅含 role 的帧均不算首 Token；
 * - 正文 content、推理内容 reasoning_content/reasoning、工具调用 tool_calls 均算首个有效 Token。
 */
public final class FirstTokenDetector {

    private FirstTokenDetector() {}

    public static boolean isFirstValidTokenChunk(JsonNode root) {
        if (root == null || !root.isObject()) {
            return false;
        }
        JsonNode choices = root.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            return false;
        }
        for (JsonNode choice : choices) {
            if (!choice.isObject()) {
                continue;
            }
            JsonNode delta = choice.get("delta");
            if (delta != null && hasEffectiveContent(delta)) {
                return true;
            }
            JsonNode message = choice.get("message");
            if (message != null && hasEffectiveContent(message)) {
                return true;
            }
            JsonNode text = choice.get("text");
            if (text != null && text.isTextual() && !text.asText().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasEffectiveContent(JsonNode node) {
        if (node == null || !node.isObject()) {
            return false;
        }
        JsonNode content = node.get("content");
        if (content != null && content.isTextual() && !content.asText().isEmpty()) {
            return true;
        }
        JsonNode reasoningContent = node.get("reasoning_content");
        if (reasoningContent != null && reasoningContent.isTextual() && !reasoningContent.asText().isEmpty()) {
            return true;
        }
        JsonNode reasoning = node.get("reasoning");
        if (reasoning != null && reasoning.isTextual() && !reasoning.asText().isEmpty()) {
            return true;
        }
        JsonNode toolCalls = node.get("tool_calls");
        if (toolCalls != null && toolCalls.isArray() && !toolCalls.isEmpty()) {
            return true;
        }
        JsonNode functionCall = node.get("function_call");
        if (functionCall != null && functionCall.isObject() && !functionCall.isEmpty()) {
            return true;
        }
        return false;
    }
}
