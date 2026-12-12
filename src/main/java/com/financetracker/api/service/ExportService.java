package com.financetracker.api.service;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.financetracker.api.dto.transaction.TransactionDtos.TransactionPage;
import com.financetracker.api.dto.transaction.TransactionDtos.TransactionResponse;
import com.financetracker.api.entity.User;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;

/**
 * Settings → Your data: everything a user owns, written straight to the response.
 *
 * Transactions are read a page at a time with the ledger's keyset paging, one short read-only
 * transaction per page, so memory and DB locks stay flat however long the ledger is. Only live rows
 * (deletedAt IS NULL) are exported; the list methods reused here already filter them.
 */
@Service
public class ExportService {

    static final int PAGE_SIZE = 500;

    /** Column names match the app's import (src/validation/settings.ts importRowSchema), so an export re-imports. */
    static final String[] CSV_HEADER = {"occurredOn", "type", "amount", "currency", "baseAmount", "baseCurrency",
            "account", "transferAccount", "transferAmount", "transferCurrency", "category", "merchant", "notes"};

    private final TransactionService transactions;
    private final AccountService accounts;
    private final CategoryService categories;
    private final BudgetService budgets;
    private final SavingsService savings;
    private final RecurringService recurring;
    private final ExchangeRateService exchangeRates;
    private final SettingsService settings;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ExportService(TransactionService transactions, AccountService accounts, CategoryService categories,
                         BudgetService budgets, SavingsService savings, RecurringService recurring,
                         ExchangeRateService exchangeRates, SettingsService settings, ObjectMapper mapper, Clock clock) {
        this.transactions = transactions;
        this.accounts = accounts;
        this.categories = categories;
        this.budgets = budgets;
        this.savings = savings;
        this.recurring = recurring;
        this.exchangeRates = exchangeRates;
        this.settings = settings;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** The ledger, one row per transaction, newest first. */
    public void writeCsv(String userId, Writer out) throws IOException {
        csvLine(out, CSV_HEADER);
        forEachTransaction(userId, t -> csvLine(out, t.occurredOn().toString(), t.type().name(), money(t.amount()),
                t.currency(), money(t.baseAmount()), t.baseCurrency(), text(t.accountName()),
                text(t.transferAccountName()), money(t.transferAmount()), t.transferCurrency(),
                text(t.categoryName()), text(t.merchant()), text(t.notes())));
        out.flush();
    }

    /** Everything, in the same shapes the API returns (money as decimal strings). */
    public void writeJson(User user, OutputStream out) throws IOException {
        String userId = user.getId();
        try (JsonGenerator g = mapper.createGenerator(out)) {
            g.writeStartObject();
            g.writeObjectField("exportedAt", Instant.now(clock));
            g.writeObjectField("settings", settings.get(user));
            g.writeObjectField("accounts", accounts.list(userId, true));
            g.writeObjectField("categories", categories.list(userId, null, true));
            g.writeObjectField("budgets", budgets.list(userId, null));
            var goals = savings.listGoals(userId);
            g.writeObjectField("savingsGoals", goals);
            g.writeArrayFieldStart("goalContributions");
            for (var goal : goals) {
                for (var c : savings.listContributions(userId, goal.id())) g.writeObject(c);
            }
            g.writeEndArray();
            g.writeObjectField("recurring", recurring.list(userId));
            g.writeObjectField("exchangeRates", exchangeRates.list(userId));
            g.writeArrayFieldStart("transactions");
            forEachTransaction(userId, g::writeObject);
            g.writeEndArray();
            g.writeEndObject();
        }
    }

    private interface RowWriter {
        void write(TransactionResponse t) throws IOException;
    }

    private void forEachTransaction(String userId, RowWriter row) throws IOException {
        String cursor = null;
        do {
            TransactionPage page = transactions.list(userId, null, null, null, null, null, cursor, PAGE_SIZE);
            for (TransactionResponse t : page.items()) row.write(t);
            cursor = page.nextCursor();
        } while (cursor != null);
    }

    // ── CSV (RFC 4180) ───────────────────────────────────────────────────

    static void csvLine(Writer out, String... cells) throws IOException {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) out.write(',');
            out.write(quote(cells[i]));
        }
        out.write("\r\n");
    }

    static String quote(String cell) {
        if (cell == null) return "";
        boolean needsQuotes = cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0
                || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0;
        return needsQuotes ? '"' + cell.replace("\"", "\"\"") + '"' : cell;
    }

    /**
     * User-typed text only. A cell starting with = + - @ (or tab/CR) runs as a formula when the file is
     * opened in a spreadsheet (CSV injection), so it gets a leading apostrophe. Amounts never need it.
     */
    static String text(String s) {
        if (s == null || s.isEmpty()) return s;
        return "=+-@\t\r".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
    }

    private static String money(BigDecimal v) {
        return v == null ? null : v.toPlainString();
    }
}
