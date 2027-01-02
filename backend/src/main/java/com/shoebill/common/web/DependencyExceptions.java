package com.shoebill.common.web;

import java.sql.SQLException;
import java.util.concurrent.TimeoutException;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.rocketmq.client.apis.ClientException;
import org.redisson.client.RedisException;
import org.springframework.dao.DataAccessException;

/**
 * 外部依赖异常判定工具（不可实例化）。
 * 统一识别 Redis、数据库/SQL/MyBatis、RocketMQ 客户端及超时类异常，用于 Fail-Closed 503 降级判断。
 */
public final class DependencyExceptions {

    private DependencyExceptions() {
    }

    /** 沿 {@code cause} 链向下最多检查 16 层，命中任一受支持的依赖或超时异常类型即返回 {@code true}。 */
    public static boolean isDependencyUnavailable(Throwable throwable) {
        Throwable cur = throwable;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof RedisException
                    || cur instanceof DataAccessException
                    || cur instanceof SQLException
                    || cur instanceof PersistenceException
                    || cur instanceof ClientException
                    || cur instanceof TimeoutException) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }
}
