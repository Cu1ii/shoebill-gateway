package com.shoebill.resourcegroup;

import java.util.List;
import java.util.Optional;

public interface ResourceGroupApi {

    UserGroupView getUserGroup(long userId);

    Optional<UserGroupView> getGroupById(long groupId);

    void assignUserToGroup(long userId, String userCode, long groupId);

    Optional<GroupModelPolicyView> getGroupModelPolicy(long groupId, long modelId);

    List<GroupModelPolicyView> getAuthorizedModels(long groupId);

    List<GroupModelPolicyView> listAllGroupModels();

    List<UserGroupView> listAllGroups();

    void reloadNow();
}
