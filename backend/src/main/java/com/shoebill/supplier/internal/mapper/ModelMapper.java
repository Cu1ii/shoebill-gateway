package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.ModelRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ModelMapper {
    List<ModelRow> selectAll();

    ModelRow selectById(@Param("id") Long id);

    ModelRow selectByProviderAndCode(@Param("providerId") Long providerId,
                                    @Param("modelCode") String modelCode);

    ModelRow selectBySupplierModelCode(@Param("supplierModelCode") String supplierModelCode);

    List<ModelRow> selectByModelCode(@Param("modelCode") String modelCode);

    List<ModelRow> selectByProviderId(@Param("providerId") Long providerId);

    int insert(ModelRow row);

    int updateById(ModelRow row);
}
