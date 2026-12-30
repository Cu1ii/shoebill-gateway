package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.UserRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserMapper {
    List<UserRow> selectAll();

    UserRow selectById(@Param("id") Long id);

    UserRow selectByName(@Param("name") String name);

    long countByGroupId(@Param("groupId") Long groupId);

    UserRow selectQuotaById(@Param("id") Long id);

    int insert(UserRow row);

    int updateById(UserRow row);

    int updateQuotaConfig(@Param("id") Long id,
                          @Param("quotaLimit") BigDecimal quotaLimit,
                          @Param("quotaPeriod") String quotaPeriod,
                          @Param("quotaWindowStartTime") LocalDateTime quotaWindowStartTime);

    int updateQuotaSnapshot(@Param("id") Long id,
                            @Param("windowStartTime") LocalDateTime windowStartTime,
                            @Param("quotaUsed") BigDecimal quotaUsed);
}
