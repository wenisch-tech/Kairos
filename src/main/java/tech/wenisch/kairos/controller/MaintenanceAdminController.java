package tech.wenisch.kairos.controller;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.MaintenanceRecurrence;
import tech.wenisch.kairos.entity.MaintenanceWindow;
import tech.wenisch.kairos.entity.NotificationScopeType;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.ApplicationVersionService;
import tech.wenisch.kairos.service.MaintenanceWindowService;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;

@Controller
@RequestMapping("/admin/maintenance")
@RequiredArgsConstructor
public class MaintenanceAdminController {

    private final MaintenanceWindowService maintenanceWindowService;
    private final ResourceGroupService resourceGroupService;
    private final ResourceService resourceService;
    private final ApplicationTimeService applicationTimeService;
    private final ApplicationVersionService applicationVersionService;

    @ModelAttribute("currentRequestUri")
    public String currentRequestUri(HttpServletRequest request) {
        return request != null ? request.getRequestURI() : "";
    }

    @ModelAttribute("appVersion")
    public String appVersion() {
        return applicationVersionService.getVersion();
    }

    @GetMapping
    public String list(Model model) {
        List<MaintenanceWindow> windows = maintenanceWindowService.findAll();
        model.addAttribute("windows", windows);
        model.addAttribute("ongoingIds", maintenanceWindowService.findOngoing().stream().map(MaintenanceWindow::getId).toList());
        return "admin/maintenance";
    }

    @GetMapping("/new")
    public String newForm(Model model) {
        LocalDateTime start = applicationTimeService.now().plusHours(1).withMinute(0).withSecond(0).withNano(0);
        return form(model, MaintenanceWindow.builder().startAt(start).endAt(start.plusHours(1)).build(), false);
    }

    @GetMapping("/edit/{id}")
    public String editForm(@PathVariable Long id, Model model, RedirectAttributes redirectAttributes) {
        return maintenanceWindowService.findById(id)
                .map(window -> form(model, window, true))
                .orElseGet(() -> {
                    redirectAttributes.addFlashAttribute("errorMessage", "Maintenance window not found.");
                    return "redirect:/admin/maintenance";
                });
    }

    @PostMapping("/new")
    public String create(@RequestParam String name,
                         @RequestParam(required = false) String description,
                         @RequestParam String startAt,
                         @RequestParam String endAt,
                         @RequestParam(defaultValue = "NONE") MaintenanceRecurrence recurrence,
                         @RequestParam(defaultValue = "false") boolean active,
                         @RequestParam(defaultValue = "ALL") NotificationScopeType scopeType,
                         @RequestParam(value = "scopedGroupIds", required = false) List<Long> scopedGroupIds,
                         @RequestParam(value = "scopedResourceIds", required = false) List<Long> scopedResourceIds,
                         RedirectAttributes redirectAttributes) {
        return save(new MaintenanceWindow(), null, name, description, startAt, endAt, recurrence, active,
                scopeType, scopedGroupIds, scopedResourceIds, redirectAttributes);
    }

    @PostMapping("/edit/{id}")
    public String update(@PathVariable Long id,
                         @RequestParam String name,
                         @RequestParam(required = false) String description,
                         @RequestParam String startAt,
                         @RequestParam String endAt,
                         @RequestParam(defaultValue = "NONE") MaintenanceRecurrence recurrence,
                         @RequestParam(defaultValue = "false") boolean active,
                         @RequestParam(defaultValue = "ALL") NotificationScopeType scopeType,
                         @RequestParam(value = "scopedGroupIds", required = false) List<Long> scopedGroupIds,
                         @RequestParam(value = "scopedResourceIds", required = false) List<Long> scopedResourceIds,
                         RedirectAttributes redirectAttributes) {
        MaintenanceWindow window = maintenanceWindowService.findById(id).orElse(null);
        if (window == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "Maintenance window not found.");
            return "redirect:/admin/maintenance";
        }
        return save(window, id, name, description, startAt, endAt, recurrence, active,
                scopeType, scopedGroupIds, scopedResourceIds, redirectAttributes);
    }

    @PostMapping("/delete/{id}")
    public String delete(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        maintenanceWindowService.delete(id);
        redirectAttributes.addFlashAttribute("successMessage", "Maintenance window deleted.");
        return "redirect:/admin/maintenance";
    }

    private String save(MaintenanceWindow window, Long id, String name, String description, String startAt,
                        String endAt, MaintenanceRecurrence recurrence, boolean active, NotificationScopeType scopeType,
                        List<Long> groupIds, List<Long> resourceIds, RedirectAttributes redirectAttributes) {
        try {
            window.setName(name == null ? "" : name.trim());
            window.setDescription(description == null || description.isBlank() ? null : description.trim());
            // The form works in the configured display time zone; storage is UTC.
            window.setStartAt(applicationTimeService.parseDisplayDateTime(startAt));
            window.setEndAt(applicationTimeService.parseDisplayDateTime(endAt));
            window.setRecurrence(recurrence);
            window.setActive(active);
            window.setScopeType(scopeType);
            maintenanceWindowService.save(window, groupIds, resourceIds);
            redirectAttributes.addFlashAttribute("successMessage", "Maintenance window '" + window.getName() + "' saved.");
            return "redirect:/admin/maintenance";
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
            return "redirect:/admin/maintenance/" + (id == null ? "new" : "edit/" + id);
        }
    }

    private String form(Model model, MaintenanceWindow window, boolean editMode) {
        model.addAttribute("window", window);
        model.addAttribute("editMode", editMode);
        model.addAttribute("allGroups", resourceGroupService.findAllHierarchical());
        model.addAttribute("allResources", resourceService.findAll());
        model.addAttribute("recurrences", MaintenanceRecurrence.values());
        return "admin/maintenance-form";
    }
}
