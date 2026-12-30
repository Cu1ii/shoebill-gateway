package com.shoebill.gateway.web;

import java.sql.SQLException;
import java.util.concurrent.TimeoutException;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.rocketmq.client.apis.ClientException;
import org.redisson.client.RedisException;
import org.springframework.dao.DataAccessException;

public final class DependencyExceptions {

    private DependencyExceptions() {
    }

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
