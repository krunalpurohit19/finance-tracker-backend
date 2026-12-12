package com.financetracker.api.service;

import org.junit.jupiter.api.Test;

import java.io.StringWriter;

import static org.assertj.core.api.Assertions.assertThat;

class ExportServiceTest {

    @Test
    void csvCellsAreQuotedPerRfc4180() throws Exception {
        StringWriter out = new StringWriter();
        ExportService.csvLine(out, "plain", "a,b", "say \"hi\"", "two\nlines", null, "");
        assertThat(out).hasToString("plain,\"a,b\",\"say \"\"hi\"\"\",\"two\nlines\",,\r\n");
    }

    @Test
    void userTextThatASpreadsheetWouldRunIsDefused() {
        assertThat(ExportService.text("=HYPERLINK(\"x\")")).isEqualTo("'=HYPERLINK(\"x\")");
        assertThat(ExportService.text("+91 refund")).isEqualTo("'+91 refund");
        assertThat(ExportService.text("-5 off")).isEqualTo("'-5 off");
        assertThat(ExportService.text("@home")).isEqualTo("'@home");
        assertThat(ExportService.text("Swiggy")).isEqualTo("Swiggy");
        assertThat(ExportService.text(null)).isNull();
    }
}
