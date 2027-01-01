package com.shoebill.identity.internal.mapper;

import com.shoebill.identity.internal.entity.ApiKeyRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ApiKeyMapper {

    List<ApiKeyRow> selectAllNonDeleted();

    ApiKeyRow selectById(@Param("id") Long id);

    ApiKeyRow selectByKeyHash(@Param("keyHash") String keyHash);

    List<ApiKeyRow> selectByUserId(@Param("userId") Long userId);

    int insert(ApiKeyRow row);

    int updateStatus(@Param("id") Long id, @Param("status") String status);

    int touchLastUsedTime(@Param("id") Long id,
                          @Param("lastUsedTime") LocalDateTime lastUsedTime);
}
