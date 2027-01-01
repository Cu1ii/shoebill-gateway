package com.shoebill.consumption.internal.mapper;

import com.shoebill.consumption.internal.mapper.entity.UserQuotaRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserQuotaMapper {
    List<UserQuotaRow> selectAll();

    UserQuotaRow selectByUserId(@Param("userId") Long userId);

    int upsert(UserQuotaRow row);

    int updateQuotaSnapshotMonotonic(
            @Param("userId") Long userId,
            @Param("quotaWindowStartTime") LocalDateTime quotaWindowStartTime,
            @Param("quotaUsed") BigDecimal quotaUsed,
            @Param("quotaReserved") BigDecimal quotaReserved,
            @Param("overageUsd") BigDecimal overageUsd,
            @Param("pausedForOverage") Integer pausedForOverage
    );
}
