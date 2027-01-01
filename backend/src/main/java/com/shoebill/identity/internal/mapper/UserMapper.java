package com.shoebill.identity.internal.mapper;

import com.shoebill.identity.internal.entity.UserRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UserMapper {

    List<UserRow> selectAll();

    UserRow selectById(@Param("id") Long id);

    UserRow selectByCode(@Param("userCode") String userCode);

    UserRow selectByName(@Param("name") String name);

    int insert(UserRow row);

    int updateStatus(@Param("id") Long id, @Param("status") String status);
}
