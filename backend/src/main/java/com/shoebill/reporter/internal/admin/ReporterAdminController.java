package com.shoebill.reporter.internal.admin;

import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardLiveResponse;
import com.shoebill.reporter.internal.service.ReporterLiveDashboardService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/api/dashboard")
public class ReporterAdminController {

    private final ReporterLiveDashboardService liveDashboardService;

    public ReporterAdminController(ReporterLiveDashboardService liveDashboardService) {
        this.liveDashboardService = liveDashboardService;
    }

    @GetMapping("/live")
    public DashboardLiveResponse getDashboardLive(
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "window", required = false) String window
    ) {
        return liveDashboardService.getLiveDashboard(modelId, groupId, window);
    }
}
