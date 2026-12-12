package com.financetracker.api;

import com.financetracker.api.dto.account.AccountDtos.CreateAccountRequest;
import com.financetracker.api.controller.PublicPagesController;
import com.financetracker.api.dto.auth.RecoveryDtos.ResetPasswordRequest;
import com.financetracker.api.dto.auth.SignInRequest;
import com.financetracker.api.dto.auth.SignUpRequest;
import com.financetracker.api.exception.ApiException;
import com.financetracker.api.repository.UserRepository;
import com.financetracker.api.service.AccountRecoveryService;
import com.financetracker.api.service.Mailer;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.financetracker.api.dto.recurring.RecurringDtos.CreateRecurringRequest;
import com.financetracker.api.dto.transaction.TransactionDtos.CreateTransactionRequest;
import com.financetracker.api.dto.transaction.TransactionDtos.TransactionPage;
import com.financetracker.api.entity.FinancialAccount;
import com.financetracker.api.entity.enums.AccountType;
import com.financetracker.api.entity.enums.CategoryKind;
import com.financetracker.api.entity.enums.Frequency;
import com.financetracker.api.entity.enums.TransactionType;
import com.financetracker.api.repository.FinancialAccountRepository;
import com.financetracker.api.service.AccountService;
import com.financetracker.api.service.AuthService;
import com.financetracker.api.service.CategoryService;
import com.financetracker.api.service.RecurringService;
import com.financetracker.api.service.ReportService;
import com.financetracker.api.service.TransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The whole application against a real MySQL 8.4 (Testcontainers; skipped when Docker isn't running).
 * Covers what mocked repositories can't prove: the Flyway migrations and schema validation, GROUP BY
 * and keyset queries, CHECK constraints, the recurring unique key and optimistic locking.
 */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-that-is-at-least-32-chars")
@Testcontainers(disabledWithoutDocker = true)
class MySqlIntegrationTest {

    @Container
    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4");

    static final LocalDate DAY = LocalDate.of(2026, 3, 9);

    @Autowired AuthService auth;
    @Autowired AccountService accounts;
    @Autowired CategoryService categories;
    @Autowired TransactionService transactions;
    @Autowired RecurringService recurring;
    @Autowired ReportService reports;
    @Autowired FinancialAccountRepository accountRepo;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountRecoveryService recovery;
    @Autowired PublicPagesController pages;
    @Autowired UserRepository users;
    @Autowired com.financetracker.api.service.ExportService export;
    @MockitoBean Mailer mailer; // capture the emailed codes instead of sending them

    String userId;
    String email;
    String bank;
    String cash;

    @BeforeEach
    void newUser() {
        SignUpRequest signUp = new SignUpRequest();
        signUp.setName("IT");
        email = UUID.randomUUID() + "@example.test";
        signUp.setEmail(email);
        signUp.setPassword("long-enough-password");
        userId = auth.signUp(signUp).getUser().getId();
        bank = account("Bank", "1000");
        cash = account("Cash", "0");
    }

    @Test
    void balancesAndReportsAddUp() {
        String food = categories.list(userId, CategoryKind.EXPENSE, false).get(0).id();
        tx(TransactionType.INCOME, "5000", bank, null, null);
        tx(TransactionType.EXPENSE, "500.25", bank, null, food);
        tx(TransactionType.EXPENSE, "99.75", bank, null, null); // uncategorised: the NULL group
        tx(TransactionType.TRANSFER, "400", bank, cash, null);

        assertThat(accounts.get(userId, bank).balance()).isEqualByComparingTo("5000.00"); // 1000 + 5000 − 600 − 400
        assertThat(accounts.get(userId, cash).balance()).isEqualByComparingTo("400");

        var dashboard = reports.getDashboard(userId, "custom", DAY, DAY);
        assertThat(dashboard.income()).isEqualByComparingTo("5000");
        assertThat(dashboard.expenses()).isEqualByComparingTo("600"); // the transfer is not an expense
        assertThat(dashboard.netWorth()).isEqualByComparingTo("5400");
        assertThat(dashboard.spendingByCategory()).hasSize(2);
        assertThat(dashboard.spendingByCategory().get(1).categoryName()).isEqualTo("Uncategorized");

        var analytics = reports.getAnalytics(userId, "custom", DAY, DAY);
        assertThat(analytics.monthly()).singleElement().satisfies(m -> assertThat(m.month()).isEqualTo("2026-03"));
        assertThat(analytics.byAccount()).singleElement().satisfies(a -> assertThat(a.transactionCount()).isEqualTo(4));
        assertThat(reports.getNetWorth(userId, 3).history()).hasSize(3);
    }

    @Test
    void pagingVisitsEveryTransactionExactlyOnce() {
        List<String> created = new ArrayList<>();
        for (int i = 0; i < 5; i++) created.add(tx(TransactionType.EXPENSE, "1", bank, null, null)); // same day
        List<String> seen = new ArrayList<>();
        String cursor = null;
        do {
            TransactionPage page = transactions.list(userId, null, null, null, null, null, cursor, 2);
            page.items().forEach(t -> seen.add(t.id()));
            cursor = page.nextCursor();
        } while (cursor != null);
        assertThat(seen).hasSize(5).containsExactlyInAnyOrderElementsOf(created);
    }

    @Test
    void theDatabaseRefusesWhatTheApplicationNeverWrites() {
        // MySQL reports a CHECK violation as a generic error (3819), so match on the constraint name.
        String id = tx(TransactionType.EXPENSE, "10", bank, null, null);
        assertThatThrownBy(() -> jdbc.update("UPDATE transactions SET amount = 0 WHERE id = ?", id))
                .hasMessageContaining("chk_tx_amount_positive");
        assertThatThrownBy(() -> jdbc.update("UPDATE transactions SET transfer_account_id = ? WHERE id = ?", cash, id))
                .hasMessageContaining("chk_tx_transfer_shape"); // an expense with a second account
        assertThatThrownBy(() -> jdbc.update("UPDATE transactions SET fx_rate = 0 WHERE id = ?", id))
                .hasMessageContaining("chk_tx_fx_rate_positive");
        // ...but a negative opening balance is legitimate
        assertThat(jdbc.update("UPDATE financial_accounts SET opening_balance = -50 WHERE id = ?", bank)).isEqualTo(1);
    }

    @Test
    void aStaleEditIsRefused() {
        FinancialAccount stale = accountRepo.findById(bank).orElseThrow(); // detached: no transaction here
        jdbc.update("UPDATE financial_accounts SET name = 'Renamed elsewhere', version = version + 1 WHERE id = ?", bank);
        stale.setName("My edit");
        assertThatThrownBy(() -> accountRepo.save(stale)).isInstanceOf(OptimisticLockingFailureException.class);
    }

    @Test
    void recurringGenerationIsIdempotent() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata")); // the default user timezone
        recurring.create(userId, new CreateRecurringRequest("Milk", TransactionType.EXPENSE, new BigDecimal("30"), null,
                bank, null, null, null, null, Frequency.DAILY, 1, today.minusDays(2), null, null));
        assertThat(recurring.generate(userId).created()).isEqualTo(3);
        assertThat(recurring.generate(userId).created()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id = ? AND recurring_id IS NOT NULL",
                Integer.class, userId)).isEqualTo(3);
    }

    @Test
    void aRetriedCreateWithTheSameIdempotencyKeyPostsOnce() {
        var req = new CreateTransactionRequest(TransactionType.EXPENSE, new BigDecimal("75"), bank, null, null, null,
                DAY, null, null, null);
        String first = transactions.create(userId, req, "key-1").id();
        assertThat(transactions.create(userId, req, "key-1").id()).isEqualTo(first);
        assertThat(transactions.create(userId, req, "key-2").id()).isNotEqualTo(first);
        assertThat(accounts.get(userId, bank).balance()).isEqualByComparingTo("850"); // 1000 − 75 − 75
    }

    @Test
    void passwordResetByEmailedCode() {
        recovery.requestPasswordReset(email);
        String code = lastEmailedCode();
        String wrong = code.equals("000000") ? "111111" : "000000";

        assertThatThrownBy(() -> recovery.resetPassword(new ResetPasswordRequest(email, wrong, "a-brand-new-password")))
                .isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT attempts FROM email_codes WHERE user_id = ? AND purpose = 'RESET_PASSWORD'",
                Integer.class, userId)).isEqualTo(1); // counted although the request failed

        recovery.resetPassword(new ResetPasswordRequest(email, code, "a-brand-new-password"));
        SignInRequest signIn = new SignInRequest();
        signIn.setEmail(email);
        signIn.setPassword("a-brand-new-password");
        assertThat(auth.signIn(signIn).getAccessToken()).isNotBlank();
        // one use only
        assertThatThrownBy(() -> recovery.resetPassword(new ResetPasswordRequest(email, code, "yet-another-password")))
                .isInstanceOf(ApiException.class);
        // an unknown address gets no email and no error
        recovery.requestPasswordReset("nobody@example.test");
        verify(mailer, times(1)).send(any(), any(), any());
    }

    @Test
    void emailVerificationByCodeAndFiveWrongGuessesBurnIt() {
        recovery.sendVerification(userId);
        String code = lastEmailedCode();
        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> recovery.verifyEmail(userId, wrong)).isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(() -> recovery.verifyEmail(userId, code)).isInstanceOf(ApiException.class); // burnt
        assertThat(users.findById(userId).orElseThrow().isEmailVerified()).isFalse();

        recovery.sendVerification(userId);
        recovery.verifyEmail(userId, lastEmailedCode());
        assertThat(users.findById(userId).orElseThrow().isEmailVerified()).isTrue();
    }

    @Test
    void theWebPageDeletesOnlyWithTheRightPassword() {
        assertThat(pages.deleteAccount(email, "not-the-password")).contains("don't match");
        assertThat(users.findById(userId).orElseThrow().getDeletedAt()).isNull();
        assertThat(pages.deleteAccount(email, "long-enough-password")).contains("Your account is deleted");
        assertThat(users.findById(userId).orElseThrow().getDeletedAt()).isNotNull();
    }

    @Test
    void aDeletedAccountFreesItsEmailButKeepsItsRows() {
        String food = categories.list(userId, CategoryKind.EXPENSE, false).get(0).id();
        tx(TransactionType.EXPENSE, "10", bank, null, food);
        assertThat(pages.deleteAccount(email, "long-enough-password")).contains("Your account is deleted");

        SignUpRequest again = new SignUpRequest();
        again.setName("Again");
        again.setEmail(email.toUpperCase()); // the unique key stays case-insensitive
        again.setPassword("another-long-password");
        String newId = auth.signUp(again).getUser().getId();
        assertThat(newId).isNotEqualTo(userId);

        // soft delete: the old user and its ledger are still there
        assertThat(users.findById(userId).orElseThrow().getDeletedAt()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id = ?", Long.class, userId)).isEqualTo(1);

        // sign-in reaches the new account; a second active account with the address is refused
        SignInRequest in = new SignInRequest();
        in.setEmail(email);
        in.setPassword("another-long-password");
        assertThat(auth.signIn(in).getUser().getId()).isEqualTo(newId);
        assertThatThrownBy(() -> auth.signUp(again)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO users (id, email, email_verified) VALUES (?, ?, 0)", UUID.randomUUID().toString(), email))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void exportWritesEveryLiveTransaction() throws Exception {
        String food = categories.list(userId, CategoryKind.EXPENSE, false).get(0).id();
        tx(TransactionType.EXPENSE, "500.25", bank, null, food);
        tx(TransactionType.TRANSFER, "400", bank, cash, null);
        String gone = tx(TransactionType.INCOME, "9", bank, null, null);
        transactions.remove(userId, gone);

        var csv = new java.io.StringWriter();
        export.writeCsv(userId, csv);
        String[] lines = csv.toString().split("\r\n");
        assertThat(lines).hasSize(3); // header + the two live rows
        assertThat(lines[0]).startsWith("occurredOn,type,amount,");
        assertThat(csv.toString()).contains("2026-03-09,EXPENSE,500.2500,INR,500.2500,INR,Bank,,,,")
                .contains("2026-03-09,TRANSFER,400.0000,INR,400.0000,INR,Bank,Cash,").doesNotContain("INCOME");

        var json = new java.io.ByteArrayOutputStream();
        export.writeJson(users.findById(userId).orElseThrow(), json);
        var tree = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json.toByteArray());
        assertThat(tree.get("transactions")).hasSize(2);
        assertThat(tree.get("transactions").get(0).get("amount").isTextual()).isTrue();
        assertThat(tree.get("accounts")).hasSize(2);
        assertThat(tree.has("settings")).isTrue();
    }

    private String lastEmailedCode() {
        var text = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).send(eq(email), any(), text.capture());
        var m = java.util.regex.Pattern.compile("\\b(\\d{6})\\b").matcher(text.getValue());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    // ── fixtures ─────────────────────────────────────────────────────────

    private String account(String name, String opening) {
        return accounts.create(userId, new CreateAccountRequest(name, AccountType.BANK, null, "INR",
                new BigDecimal(opening), null, null, null, null, null)).id();
    }

    private String tx(TransactionType type, String amount, String from, String to, String categoryId) {
        return transactions.create(userId, new CreateTransactionRequest(type, new BigDecimal(amount), from, to, null,
                categoryId, DAY, null, null, null)).id();
    }
}
