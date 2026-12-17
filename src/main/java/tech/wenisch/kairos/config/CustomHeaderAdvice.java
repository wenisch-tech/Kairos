package tech.wenisch.kairos.config;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.CustomHeaderService;
import tech.wenisch.kairos.service.LatencyThresholdService;

@ControllerAdvice
@RequiredArgsConstructor
public class CustomHeaderAdvice {

    private final CustomHeaderService customHeaderService;
    private final ApplicationTimeService applicationTimeService;
    private final LatencyThresholdService latencyThresholdService;

    @ModelAttribute("customHeadersHtml")
    public String customHeadersHtml(HttpServletRequest request) {
        boolean isAdminPage = request.getRequestURI().startsWith(request.getContextPath() + "/admin");
        return customHeaderService.getHtmlForPage(isAdminPage);
    }

    @ModelAttribute("timeZoneId")
    public String timeZoneId() {
        return applicationTimeService.timeZoneId();
    }

    @ModelAttribute("latencyThresholds")
    public java.util.Map<String, Integer> latencyThresholds() {
        return latencyThresholdService.thresholds();
    }

    @ModelAttribute("latencyThresholdStyle")
    public String latencyThresholdStyle() {
        return latencyThresholdService.style();
    }

    @ModelAttribute("timeZoneLabel")
    public String timeZoneLabel() {
        return applicationTimeService.timeZoneLabel();
    }
}
