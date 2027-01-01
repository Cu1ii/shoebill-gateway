package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.SupplierBalanceLedgerRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface SupplierBalanceLedgerMapper {
    SupplierBalanceLedgerRow selectBySettlementKey(@Param("settlementKey") String settlementKey);

    List<SupplierBalanceLedgerRow> selectByProviderId(@Param("providerId") Long providerId,
                                                     @Param("limit") int limit);

    int insertIgnore(SupplierBalanceLedgerRow row);
}
