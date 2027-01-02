package com.shoebill.reporter.internal.admin;

import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardLiveResponse;
import com.shoebill.reporter.internal.service.ReporterLiveDashboardService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实况看板管理端接口，向管理后台提供模型、分组、用户及窗口趋势等实时聚合数据。
 */
@RestController
@RequestMapping("/admin/api/dashboard")
public class ReporterAdminController {

    private final ReporterLiveDashboardService liveDashboardService;

    public ReporterAdminController(ReporterLiveDashboardService liveDashboardService) {
        this.liveDashboardService = liveDashboardService;
    }

    /**
     * 按可选模型、分组及时间窗口查询实况看板聚合结果。
     */
    @GetMapping("/live")
    public DashboardLiveResponse getDashboardLive(
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "window", required = false) String window
    ) {
        return liveDashboardService.getLiveDashboard(modelId, groupId, window);
    }
}
