package com.financetracker.api.controller;

import com.financetracker.api.entity.User;
import com.financetracker.api.exception.ApiException;
import com.financetracker.api.security.SecurityUtils;
import com.financetracker.api.service.ExportService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * GET /api/v1/settings/export?format=csv|json — a file download, not the JSON envelope.
 * Streamed on the request thread, so the security context and no async timeout apply.
 */
@RestController
public class ExportController {

    private final ExportService exportService;
    private final Clock clock;

    public ExportController(ExportService exportService, Clock clock) {
        this.exportService = exportService;
        this.clock = clock;
    }

    @GetMapping("/api/v1/settings/export")
    public void export(@RequestParam(defaultValue = "csv") String format, HttpServletResponse response) throws IOException {
        if (!format.equals("csv") && !format.equals("json")) {
            // Checked before anything is written: once streaming starts, the status can't change.
            throw ApiException.validationFailed("Unsupported format", Map.of("format", List.of("Use csv or json")));
        }
        User user = SecurityUtils.currentUser();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store"); // personal financial data
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"finance-" + LocalDate.now(clock) + "." + format + "\"");
        if (format.equals("csv")) {
            response.setContentType("text/csv;charset=UTF-8");
            exportService.writeCsv(user.getId(),
                    new BufferedWriter(new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8)));
        } else {
            response.setContentType("application/json;charset=UTF-8");
            exportService.writeJson(user, response.getOutputStream());
        }
    }
}
