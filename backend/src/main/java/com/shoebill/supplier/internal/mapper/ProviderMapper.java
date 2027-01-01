package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.util.List;

@Mapper
public interface ProviderMapper {
    List<ProviderRow> selectAll();

    ProviderRow selectById(@Param("id") Long id);

    ProviderRow selectByCode(@Param("providerCode") String providerCode);

    ProviderRow selectByName(@Param("name") String name);

    int insert(ProviderRow row);

    int updateById(ProviderRow row);

    int updateBalanceSnapshot(@Param("providerId") Long providerId,
                              @Param("balanceUsd") BigDecimal balanceUsd,
                              @Param("overageUsd") BigDecimal overageUsd,
                              @Param("balanceSeq") Long balanceSeq,
                              @Param("balancePaused") Integer balancePaused);

    int deleteById(@Param("id") Long id);
}
