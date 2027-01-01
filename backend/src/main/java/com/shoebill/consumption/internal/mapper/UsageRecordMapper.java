package com.shoebill.consumption.internal.mapper;

import com.shoebill.consumption.internal.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionDimensionAggRow;
import com.shoebill.consumption.internal.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordQuery;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UsageRecordMapper {
    int insertIgnore(UsageRecordRow row);

    int insertBatch(@Param("items") List<UsageRecordRow> items);

    UsageRecordRow selectByRequestId(@Param("requestId") String requestId);

    long countByQuery(@Param("q") UsageRecordQuery query);

    List<UsageRecordRow> selectPageByQuery(@Param("q") UsageRecordQuery query);

    List<ProviderModelWindowAggRow> aggregateProviderModelsWindow(
            @Param("since30d") LocalDateTime since30d,
            @Param("since7d") LocalDateTime since7d,
            @Param("since5h") LocalDateTime since5h,
            @Param("providerId") Long providerId,
            @Param("modelId") Long modelId
    );

    List<ProviderModelWindowAggRow> aggregateProviderKeyModelsWindow(
            @Param("since30d") LocalDateTime since30d,
            @Param("since7d") LocalDateTime since7d,
            @Param("since5h") LocalDateTime since5h,
            @Param("providerId") Long providerId,
            @Param("providerKeyId") Long providerKeyId,
            @Param("modelId") Long modelId
    );

    List<AccountQuotaTrendAggRow> aggregateAccountQuotaTrend(
            @Param("since") LocalDateTime since,
            @Param("bucketSeconds") long bucketSeconds,
            @Param("providerId") Long providerId,
            @Param("providerKeyId") Long providerKeyId,
            @Param("modelId") Long modelId
    );

    ConsumptionDimensionAggRow aggregateAnalyticsSummary(
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime,
            @Param("userId") Long userId,
            @Param("apiKeyId") Long apiKeyId,
            @Param("groupId") Long groupId,
            @Param("providerId") Long providerId,
            @Param("modelId") Long modelId,
            @Param("disposition") String disposition
    );
}
