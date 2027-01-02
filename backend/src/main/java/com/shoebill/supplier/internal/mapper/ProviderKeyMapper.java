package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ProviderKeyMapper {
    List<ProviderKeyRow> selectAll();

    ProviderKeyRow selectById(@Param("id") Long id);

    List<ProviderKeyRow> selectByProviderId(@Param("providerId") Long providerId);

    ProviderKeyRow selectByAccountCode(@Param("accountCode") String accountCode);

    ProviderKeyRow selectByProviderAndIdentity(
            @Param("providerId") Long providerId,
            @Param("externalIdentity") String externalIdentity
    );

    int insert(ProviderKeyRow row);

    int updateById(ProviderKeyRow row);

    int updateHealthState(@Param("id") Long id,
                          @Param("healthStatus") String healthStatus,
                          @Param("cooldownUntilTime") LocalDateTime cooldownUntilTime,
                          @Param("consecutiveFailures") Integer consecutiveFailures);

    int addLocalSpentUsd(@Param("id") Long id, @Param("deltaUsd") BigDecimal deltaUsd);

    int softDeleteById(@Param("id") Long id);

    int deleteById(@Param("id") Long id);

    int deleteByProviderId(@Param("providerId") Long providerId);
}
