package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.ApiKeyRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ApiKeyMapper {
    List<ApiKeyRow> selectAll();

    List<ApiKeyRow> selectAllActive();

    List<ApiKeyRow> selectAllNonDeleted();

    ApiKeyRow selectById(@Param("id") Long id);

    ApiKeyRow selectByHash(@Param("keyHash") String keyHash);

    int insert(ApiKeyRow row);

    int updateStatusById(@Param("id") Long id, @Param("status") String status);
}
