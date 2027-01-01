package com.shoebill.resourcegroup.internal.mapper;

import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UserGroupMapper {

    List<UserGroupRow> selectAll();

    UserGroupRow selectById(@Param("id") Long id);

    UserGroupRow selectByName(@Param("name") String name);

    UserGroupRow selectDefault();

    int insert(UserGroupRow row);

    int updateById(UserGroupRow row);

    int deleteById(@Param("id") Long id);
}
