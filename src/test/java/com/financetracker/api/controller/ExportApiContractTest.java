package com.financetracker.api.controller;

import com.financetracker.api.service.ExportService;
import com.financetracker.api.support.WebSliceTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.Writer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ExportController.class)
class ExportApiContractTest extends WebSliceTest {

    @MockitoBean ExportService exportService;

    @Test
    void csvIsAnUncachedAttachment() throws Exception {
        doAnswer(inv -> { inv.getArgument(1, Writer.class).write("occurredOn\r\n"); inv.getArgument(1, Writer.class).flush(); return null; })
                .when(exportService).writeCsv(eq(USER_ID), any());
        mvc.perform(get("/api/v1/settings/export").param("format", "csv").with(asUser()))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/csv;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.matchesPattern(
                        "attachment; filename=\"finance-\\d{4}-\\d{2}-\\d{2}\\.csv\"")))
                .andExpect(content().string("occurredOn\r\n"));
    }

    @Test
    void anUnknownFormatIs422BeforeAnythingIsWritten() throws Exception {
        mvc.perform(get("/api/v1/settings/export").param("format", "xml").with(asUser()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error.fieldErrors.format[0]").value("Use csv or json"));
        verifyNoInteractions(exportService);
    }

    @Test
    void signedOutIs401() throws Exception {
        mvc.perform(get("/api/v1/settings/export")).andExpect(status().isUnauthorized());
        verifyNoInteractions(exportService);
    }
}
