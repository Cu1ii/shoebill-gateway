package com.shoebill.consumption.internal.mapper;

import com.shoebill.consumption.internal.mapper.entity.ConsumptionSettlementRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ConsumptionSettlementMapper {
    ConsumptionSettlementRow selectBySettlementKey(@Param("settlementKey") String settlementKey);

    List<ConsumptionSettlementRow> selectByEventId(@Param("eventId") String eventId);

    List<ConsumptionSettlementRow> selectByRequestId(@Param("requestId") String requestId);

    List<ConsumptionSettlementRow> selectPendingReconcile(@Param("limit") int limit);

    int insertIgnore(ConsumptionSettlementRow row);

    int updateSettlementResult(ConsumptionSettlementRow row);
}
