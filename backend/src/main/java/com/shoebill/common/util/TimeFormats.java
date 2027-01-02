package com.shoebill.common.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 时间格式化与纪元毫秒转换工具（不可实例化）。
 * 统一使用 {@code Asia/Shanghai} 时区和 {@code yyyy-MM-dd HH:mm:ss} 格式，时间精度截断到秒；
 * 毫秒值小于等于 0 或空时间字符串按无值处理（返回 {@code null}），{@code null} 时间转毫秒返回 {@code 0}。
 */
public final class TimeFormats {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private TimeFormats() {}

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE).withNano(0);
    }

    public static String format(LocalDateTime dt) {
        return dt == null ? null : DATETIME_FMT.format(dt);
    }

    public static String formatEpochMs(long epochMs) {
        if (epochMs <= 0L) {
            return null;
        }
        return DATETIME_FMT.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZONE));
    }

    public static LocalDateTime fromEpochMs(long epochMs) {
        if (epochMs <= 0L) {
            return null;
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZONE).withNano(0);
    }

    public static long toEpochMs(LocalDateTime dt) {
        if (dt == null) {
            return 0L;
        }
        return dt.atZone(ZONE).toInstant().toEpochMilli();
    }

    /** 按统一格式解析非空白时间字符串（自动去除首尾空白）；格式不符时抛出日期时间解析异常。 */
    public static LocalDateTime parse(String str) {
        if (str == null || str.isBlank()) {
            return null;
        }
        return LocalDateTime.parse(str.trim(), DATETIME_FMT);
    }
}
