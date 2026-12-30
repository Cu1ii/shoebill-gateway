package com.shoebill.gateway.mapper;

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
}
