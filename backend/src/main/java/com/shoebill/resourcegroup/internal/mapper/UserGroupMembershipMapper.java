package com.shoebill.resourcegroup.internal.mapper;

import com.shoebill.resourcegroup.internal.mapper.entity.UserGroupMembershipRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface UserGroupMembershipMapper {

    List<UserGroupMembershipRow> selectAll();

    UserGroupMembershipRow selectByUserId(@Param("userId") Long userId);

    List<UserGroupMembershipRow> selectByGroupId(@Param("groupId") Long groupId);

    long countByGroupId(@Param("groupId") Long groupId);

    int upsert(UserGroupMembershipRow row);

    int reassignGroup(@Param("fromGroupId") Long fromGroupId, @Param("toGroupId") Long toGroupId);

    int deleteByUserId(@Param("userId") Long userId);
}
