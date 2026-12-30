package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.UserGroupRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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
