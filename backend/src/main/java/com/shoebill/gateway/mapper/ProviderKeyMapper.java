package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.ProviderKeyRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ProviderKeyMapper {
    List<ProviderKeyRow> selectAll();

    List<ProviderKeyRow> selectByProviderId(@Param("providerId") Long providerId);

    ProviderKeyRow selectById(@Param("id") Long id);

    int insert(ProviderKeyRow row);

    int updateStatusById(@Param("id") long id, @Param("status") String status);

    int deleteById(@Param("id") Long id);

    int deleteByProviderId(@Param("providerId") Long providerId);
}
