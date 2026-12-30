package com.shoebill.ratelimiter;

@FunctionalInterface
public interface PolicyLookup {
    PolicyParams lookup(long userId, long groupId, long modelId);
}
