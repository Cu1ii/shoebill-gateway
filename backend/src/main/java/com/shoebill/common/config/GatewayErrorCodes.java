package com.shoebill.common.config;

/**
 * 网关统一业务错误码常量集（不可实例化）。
 * 按号段划分语义：{@code 10xxxx} 认证与模型访问/参数校验、{@code 20xxxx} 限流与排队、
 * {@code 30xxxx} 上游调用与 OAuth 交换异常、{@code 40xxxx} 管理端操作与并发锁冲突、
 * {@code 50xxxx} 内部依赖及上游可用性故障。
 */
public final class GatewayErrorCodes {
    private GatewayErrorCodes() {}

    public static final String INVALID_API_KEY = "100001";
    public static final String ADMIN_UNAUTHORIZED = "100002";
    public static final String MODEL_NOT_FOUND = "100003";
    public static final String MODEL_FORBIDDEN = "100004";
    public static final String INSUFFICIENT_QUOTA = "100005";
    public static final String INVALID_REQUEST = "100006";

    public static final String SERVICE_RATE_LIMIT = "200001";
    public static final String SINGLE_REQUEST_OVER_TPM = "200002";
    public static final String QUEUE_FULL = "200003";
    public static final String QUEUE_TIMEOUT = "200004";

    public static final String UPSTREAM_429 = "300001";
    public static final String UPSTREAM_ERROR = "300002";
    public static final String EXEC_TIMEOUT = "300003";
    public static final String OAUTH_EXCHANGE_FAILED = "300004";

    public static final String ADMIN_INVALID_PARAM = "400001";
    public static final String CAPACITY_PERCENT_EXCEEDED = "400002";
    public static final String DUPLICATE_RESOURCE = "400003";
    public static final String TARGET_NOT_FOUND = "400004";
    public static final String DELETE_PROTECTED = "400005";
    public static final String CONFIG_LOCK_BUSY = "400006";
    public static final String CLIENT_PROTOCOL_UNSUPPORTED = "400007";
    public static final String OAUTH_STATE_INVALID = "400008";
    public static final String OAUTH_IDENTITY_MISMATCH = "400009";

    public static final String DEPENDENCY_UNAVAILABLE = "500001";
    public static final String INTERNAL_ERROR = "500002";
    public static final String NO_AVAILABLE_UPSTREAM = "500003";
}
