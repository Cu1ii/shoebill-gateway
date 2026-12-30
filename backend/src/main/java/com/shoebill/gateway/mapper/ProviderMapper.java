package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.ProviderRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ProviderMapper {
    List<ProviderRow> selectAll();

    ProviderRow selectById(@Param("id") Long id);

    ProviderRow selectByName(@Param("name") String name);

    int insert(ProviderRow row);

    int updateById(ProviderRow row);

    int deleteById(@Param("id") Long id);
}
