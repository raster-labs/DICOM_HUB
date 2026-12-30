package com.kauvery.dicomhub.analytics;

import com.kauvery.dicomhub.analytics.AnalyticsService.AnalyticsOverviewDto;
import com.kauvery.dicomhub.config.HubProperties;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Feature #3: AI Model Drift, SLA Turnaround & Clinical Agreement Analytics REST API.
 */
@RestController
@RequestMapping("/api/v1/analytics")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class AnalyticsController {

    private final HubProperties hubProperties;
    private final AnalyticsService analyticsService;

    public AnalyticsController(HubProperties hubProperties, AnalyticsService analyticsService) {
        this.hubProperties = hubProperties;
        this.analyticsService = analyticsService;
    }

    @GetMapping("/overview")
    public AnalyticsOverviewDto getOverview(
            @RequestParam(required = false) UUID siteId,
            @RequestParam(defaultValue = "30d") String range) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return analyticsService.computeOverview(sid, range);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> exportReport(
            @RequestParam(required = false) UUID siteId,
            @RequestParam(defaultValue = "30d") String range,
            @RequestParam(defaultValue = "csv") String format) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        if ("pdf".equalsIgnoreCase(format)) {
            byte[] pdf = analyticsService.exportPdfManagementReport(sid, range);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"dicomhub-analytics-" + range + ".pdf\"")
                    .contentType(MediaType.APPLICATION_PDF)
                    .body(pdf);
        }
        String csv = analyticsService.exportCsv(sid, range);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"dicomhub-analytics-" + range + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
