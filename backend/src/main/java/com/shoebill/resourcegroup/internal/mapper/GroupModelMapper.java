package com.shoebill.resourcegroup.internal.mapper;

import com.shoebill.resourcegroup.internal.mapper.entity.GroupModelRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface GroupModelMapper {

    List<GroupModelRow> selectAll();

    List<GroupModelRow> selectByModelId(@Param("modelId") Long modelId);

    List<GroupModelRow> selectByGroupId(@Param("groupId") Long groupId);

    GroupModelRow selectByGroupAndModel(@Param("groupId") Long groupId, @Param("modelId") Long modelId);

    int insertBatch(@Param("items") List<GroupModelRow> items);

    int deleteByModelId(@Param("modelId") Long modelId);

    int deleteByGroupId(@Param("groupId") Long groupId);
}
