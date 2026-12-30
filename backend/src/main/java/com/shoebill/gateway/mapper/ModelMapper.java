package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.ModelRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ModelMapper {
    List<ModelRow> selectAll();

    ModelRow selectById(@Param("id") Long id);

    ModelRow selectActiveById(@Param("id") Long id);

    ModelRow selectByModelCode(@Param("modelCode") String modelCode);

    long countActiveByProviderId(@Param("providerId") long providerId);

    int insert(ModelRow row);

    int updateById(ModelRow row);

    int deleteById(@Param("id") Long id);
}
