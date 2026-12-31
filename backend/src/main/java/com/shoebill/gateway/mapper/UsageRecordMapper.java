package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.gateway.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.gateway.mapper.entity.UsageRecordQuery;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UsageRecordMapper {
    int insert(UsageRecordRow row);

    int insertBatch(@Param("list") List<UsageRecordRow> list);

    List<UsageRecordRow> selectPage(UsageRecordQuery query);

    long countPage(UsageRecordQuery query);

    List<UsageRecordRow> selectRecentSince(@Param("since") LocalDateTime since, @Param("limit") int limit);

    List<ProviderModelWindowAggRow> selectProviderModelWindowStats(
            @Param("since30d") LocalDateTime since30d,
            @Param("since7d") LocalDateTime since7d,
            @Param("since5h") LocalDateTime since5h,
            @Param("providerId") Long providerId,
            @Param("providerKeyId") Long providerKeyId,
            @Param("modelId") Long modelId
    );

    List<AccountQuotaTrendAggRow> selectAccountQuotaTrend(
            @Param("since") LocalDateTime since,
            @Param("bucketSeconds") long bucketSeconds,
            @Param("providerId") Long providerId,
            @Param("providerKeyId") Long providerKeyId,
            @Param("modelId") Long modelId
    );
}
