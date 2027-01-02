package com.shoebill.resourcegroup.api;

import java.util.List;
import java.util.Optional;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.dto.UserGroupView;

/**
 * 用户组与组-模型策略的对外查询及成员分配接口。
 * 查询优先读取内存快照，未命中归属时回退到默认组；写操作落库后触发快照重载。
 */
public interface ResourceGroupApi {

    /** 查询用户所属组；无有效归属记录时返回默认组。 */
    UserGroupView getUserGroup(long userId);

    Optional<UserGroupView> getGroupById(long groupId);

    void assignUserToGroup(long userId, String userCode, long groupId);

    Optional<GroupModelPolicyView> getGroupModelPolicy(long groupId, long modelId);

    List<GroupModelPolicyView> getAuthorizedModels(long groupId);

    List<GroupModelPolicyView> listAllGroupModels();

    List<UserGroupView> listAllGroups();

    void reloadNow();
}
