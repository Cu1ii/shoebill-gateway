package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.UpstreamEntitlementWindowRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UpstreamEntitlementWindowMapper {
    List<UpstreamEntitlementWindowRow> selectByAccountId(@Param("accountId") Long accountId);

    List<UpstreamEntitlementWindowRow> selectByScopeCode(@Param("balanceScopeCode") String balanceScopeCode);

    int upsert(UpstreamEntitlementWindowRow row);
}
