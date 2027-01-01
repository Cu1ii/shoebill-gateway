package com.shoebill.common.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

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

    public static LocalDateTime parse(String str) {
        if (str == null || str.isBlank()) {
            return null;
        }
        return LocalDateTime.parse(str.trim(), DATETIME_FMT);
    }
}
