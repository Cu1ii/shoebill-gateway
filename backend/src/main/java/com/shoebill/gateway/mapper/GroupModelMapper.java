package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.GroupModelRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface GroupModelMapper {
    List<GroupModelRow> selectAll();

    List<GroupModelRow> selectByModelId(@Param("modelId") Long modelId);

    GroupModelRow selectByGroupAndModel(@Param("groupId") long groupId, @Param("modelId") long modelId);

    int insert(GroupModelRow row);

    int updateById(GroupModelRow row);

    int deleteById(@Param("id") Long id);

    int deleteByModelId(@Param("modelId") Long modelId);

    int deleteByGroupId(@Param("groupId") Long groupId);
}
