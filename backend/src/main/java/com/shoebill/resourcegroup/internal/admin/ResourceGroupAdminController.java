package com.shoebill.resourcegroup.internal.admin;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.BizException;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.GroupModelAllocationDto;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.GroupUpsertReq;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.UpsertGroupModelsReq;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.UserGroupDto;
import com.shoebill.resourcegroup.internal.service.ResourceGroupService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/api")
public class ResourceGroupAdminController {

    private final ResourceGroupService resourceGroupService;

    public ResourceGroupAdminController(ResourceGroupService resourceGroupService) {
        this.resourceGroupService = resourceGroupService;
    }

    @GetMapping("/groups")
    public List<UserGroupDto> getGroups() {
        return resourceGroupService.listGroupDtos();
    }

    @PostMapping("/groups")
    public UserGroupDto createGroup(@RequestBody GroupUpsertReq req) {
        return resourceGroupService.createGroup(req);
    }

    @PutMapping("/groups/{id}")
    public UserGroupDto updateGroup(@PathVariable("id") long id, @RequestBody GroupUpsertReq req) {
        return resourceGroupService.updateGroup(id, req);
    }

    @DeleteMapping("/groups/{id}")
    public ResponseEntity<Void> deleteGroup(@PathVariable("id") long id) {
        resourceGroupService.deleteGroup(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/group-models")
    public List<GroupModelAllocationDto> getGroupModels(
            @RequestParam(value = "modelId", required = false) Long modelId
    ) {
        return resourceGroupService.listGroupModelAllocations(modelId);
    }

    @PutMapping("/group-models")
    public List<GroupModelAllocationDto> putGroupModels(@RequestBody UpsertGroupModelsReq req) {
        if (req == null || req.modelId() == null) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "modelId 不能为空");
        }
        return resourceGroupService.replaceGroupModels(req.modelId(), req.items());
    }
}
