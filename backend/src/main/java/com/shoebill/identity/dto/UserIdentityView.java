package com.shoebill.identity.dto;

/**
 * 用户身份只读视图，供网关链路按用户 ID 快速查询基础身份信息与启停状态。
 *
 * @param userId   用户主键 ID
 * @param userCode 用户业务编码（为空时回退为 {@code usr_<id>}）
 * @param username 用户名
 * @param status   用户状态（active/disabled 等）
 */
public record UserIdentityView(
        long userId,
        String userCode,
        String username,
        String status
) {}
