package com.shoebill.ratelimiter.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redis Lua 脚本执行器，承载限流核心状态机的原子执行。
 * 启动时加载 classpath 下六个脚本：原子准入/入队（acquire_or_enqueue）、排队授权（grant_queued）、
 * 取消票据（cancel_ticket）、释放与结算（release_and_settle）、批量租约续期（renew_leases）及上游 429 降容记录（record_upstream_429）。
 * 优先使用预加载缓存的 SHA 执行 {@code EVALSHA}；遇到 NOSCRIPT（如 Redis 重启或脚本缓存清空）自动回退 {@code EVAL}
 * 并刷新 SHA 缓存，保证原子语义不中断。
 */
final class LuaScriptExecutor {

    static final String ACQUIRE_OR_ENQUEUE = "acquire_or_enqueue.lua";
    static final String GRANT_QUEUED = "grant_queued.lua";
    static final String CANCEL_TICKET = "cancel_ticket.lua";
    static final String RELEASE_AND_SETTLE = "release_and_settle.lua";
    static final String RENEW_LEASES = "renew_leases.lua";
    static final String RECORD_UPSTREAM_429 = "record_upstream_429.lua";

    private static final List<String> SCRIPT_NAMES = List.of(
            ACQUIRE_OR_ENQUEUE,
            GRANT_QUEUED,
            CANCEL_TICKET,
            RELEASE_AND_SETTLE,
            RENEW_LEASES,
            RECORD_UPSTREAM_429
    );

    private static final Logger log = LoggerFactory.getLogger(LuaScriptExecutor.class);

    private final RedissonClient redissonClient;
    private final ConcurrentHashMap<String, String> scripts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> shaCache = new ConcurrentHashMap<>();

    LuaScriptExecutor(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
        for (String name : SCRIPT_NAMES) {
            scripts.put(name, loadResource(name));
        }
    }

    /** 启动时将全部 Lua 脚本预加载至 Redis 并缓存 SHA；失败仅记录日志，后续按需懒加载。 */
    void preloadAllQuietly() {
        RScript scriptApi = redissonClient.getScript(StringCodec.INSTANCE);
        for (String name : SCRIPT_NAMES) {
            try {
                String body = scripts.get(name);
                if (body != null) {
                    String sha = scriptApi.scriptLoad(body);
                    if (sha != null && !sha.isBlank()) {
                        shaCache.put(name, sha);
                    }
                }
            } catch (Exception ex) {
                log.error("Failed to preload Lua script {} into Redis (will lazy-load on demand)", name, ex);
            }
        }
    }

    /** 以 MULTI 返回类型执行脚本，返回多元素结果列表（如决策码、原因、附加参数）。 */
    List<Object> evalMulti(String scriptName, List<Object> keys, Object... args) {
        return evalWithNoscriptFallback(scriptName, RScript.ReturnType.MULTI, keys, args);
    }

    long evalInteger(String scriptName, List<Object> keys, Object... args) {
        Number res = evalWithNoscriptFallback(scriptName, RScript.ReturnType.INTEGER, keys, args);
        return res == null ? 0L : res.longValue();
    }

    private <R> R evalWithNoscriptFallback(
            String scriptName,
            RScript.ReturnType returnType,
            List<Object> keys,
            Object... args
    ) {
        String body = scripts.get(scriptName);
        if (body == null) {
            throw new IllegalStateException("Missing Lua script in classpath: " + scriptName);
        }
        RScript scriptApi = redissonClient.getScript(StringCodec.INSTANCE);
        String sha = shaCache.computeIfAbsent(scriptName, key -> scriptApi.scriptLoad(body));
        try {
            return scriptApi.evalSha(RScript.Mode.READ_WRITE, sha, returnType, keys, args);
        } catch (RuntimeException ex) {
            if (!isNoscript(ex)) {
                throw ex;
            }
            log.warn("Redis NOSCRIPT detected for {}, falling back to EVAL and reloading SHA", scriptName);
            R result = scriptApi.eval(RScript.Mode.READ_WRITE, body, returnType, keys, args);
            try {
                String refreshed = scriptApi.scriptLoad(body);
                if (refreshed != null && !refreshed.isBlank()) {
                    shaCache.put(scriptName, refreshed);
                }
            } catch (Exception reloadEx) {
                log.warn("Failed to refresh SHA after NOSCRIPT for {}", scriptName, reloadEx);
                shaCache.remove(scriptName);
            }
            return result;
        }
    }

    private static boolean isNoscript(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth < 12) {
            String msg = cur.getMessage();
            if (msg != null && msg.contains("NOSCRIPT")) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private static String loadResource(String name) {
        String path = "lua/" + name;
        try (InputStream in = LuaScriptExecutor.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Lua resource not found: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed reading Lua resource: " + path, ex);
        }
    }
}
