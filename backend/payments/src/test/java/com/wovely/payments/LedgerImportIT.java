package com.wovely.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.AccountKind;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.models.WalletLine;
import com.wovely.payments.services.ImportService;
import com.wovely.payments.services.ImportService.CheckResult;
import com.wovely.payments.services.ImportService.ExpectedOrder;
import com.wovely.payments.services.ImportService.ExpectedWallet;
import com.wovely.payments.services.ImportService.OldTransaction;
import com.wovely.payments.services.LedgerClosedException;
import com.wovely.payments.services.LedgerService;
import com.wovely.payments.support.AbstractPostgresIT;
import com.wovely.payments.support.TestTokens;

/**
 * PLAN.md 8.4 — taking over the MongoDB wallet, told as one story on its own database: the ledger is closed, the old
 * transactions come in (twice), differences are settled or reported, and then it opens for good.
 */
@SpringBootTest(properties = { "spring.rabbitmq.listener.simple.auto-startup=false", "management.health.rabbit.enabled=false" })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LedgerImportIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(AbstractPostgresIT.IMAGE);

    static {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Autowired MockMvc mvc;
    @Autowired ImportService imports;
    @Autowired LedgerService ledger;

    private static final Instant DAY = Instant.parse("2026-11-01T10:00:00Z");

    private static OldTransaction tx(int n, String user, String type, long cents, String order, String description) {
        return new OldTransaction("t" + n, user, type, cents, order, order == null ? null : "ORD-" + order,
                order == null ? null : "ana", order == null ? null : "mihai", description, DAY.plusSeconds(n));
    }

    /** o1 open; o2 completed, partly returned, seller spent the money; o3 made cheaper by the seller; o4 lost its payment line. */
    private static final List<OldTransaction> HISTORY = List.of(
            tx(1, "ana", "TOP_UP", 10_000, null, "Top-up (demo, no real payment)"),
            tx(2, "ana", "PAYMENT", -3000, "o1", "Order ORD-o1"),
            tx(3, "ana", "PAYMENT", -2000, "o2", "Order ORD-o2"),
            tx(4, "mihai", "PAYOUT", 2000, "o2", "Payout for order ORD-o2"),
            tx(5, "mihai", "PAYMENT", -1500, "o5", "Order ORD-o5"),
            tx(6, "mihai", "PAYOUT_REVERSAL", -1000, "o2", "Return refund for order ORD-o2"),
            tx(7, "ana", "REFUND", 1000, "o2", "Return refund for order ORD-o2"),
            tx(8, "ana", "PAYMENT", -2500, "o3", "Order ORD-o3"),
            tx(9, "ana", "REFUND", 500, "o3", "Order ORD-o3 changed by seller"),
            tx(10, "ana", "REFUND", 700, "o4", "Refund for order ORD-o4"));

    @Test
    @Order(1)
    void untilTheImportIsDoneNobodyCanUseTheLedger() throws Exception {
        assertThatThrownBy(() -> ledger.topUp("ana", 100, "x")).isInstanceOf(LedgerClosedException.class);
        assertThatThrownBy(() -> ledger.hold("o", "n", "ana", "mihai", 100)).isInstanceOf(LedgerClosedException.class);
        assertThatThrownBy(() -> ledger.release("o")).isInstanceOf(LedgerClosedException.class);
        mvc.perform(get("/api/wallet").header("Authorization", TestTokens.bearer(TestTokens.buyer())))
            .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()); // healthy, so core starts and can import
    }

    @Test
    @Order(2)
    void theImportIsForCoreOnly() throws Exception {
        for (String step : List.of("start", "transactions", "check", "finish")) {
            mvc.perform(post("/internal/payments/import/" + step).header("Authorization", TestTokens.bearer(TestTokens.admin()))
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        }
    }

    @Test
    @Order(3)
    void historyComesInOnceHoweverOftenItIsSent() {
        assertThat(imports.start()).as("already finished?").isFalse();
        imports.transactions(HISTORY.subList(0, 6)); // interrupted here …
        assertThat(imports.start()).isFalse();
        imports.transactions(HISTORY); // … and started again
        imports.transactions(HISTORY);

        TrialBalance t = ledger.trialBalance();
        assertThat(t.balanced()).isTrue();
        assertThat(t.totals()).containsEntry(AccountKind.TOPUP_CLEARING, -10_000L)
                .containsEntry(AccountKind.ESCROW, 3000L + 1500L + 2000L)
                .containsEntry(AccountKind.MIGRATION_ADJUSTMENT, -700L) // the refund whose payment is missing
                .containsEntry(AccountKind.AVAILABLE, 10_000L - 3000 - 2000 + 1000 - 2500 + 500 + 700 + 2000 - 1500 - 1000);
    }

    @Test
    @Order(4)
    void differencesAreSettledForPeopleAndOnlyReportedForOrders() {
        long ana = 10_000 - 3000 - 2000 + 1000 - 2500 + 500 + 700;
        CheckResult r = imports.check(
                List.of(new ExpectedWallet("ana", ana + 25), new ExpectedWallet("mihai", -500), new ExpectedWallet("new", 0)),
                List.of(new ExpectedOrder("o1", 3000), new ExpectedOrder("o2", 0), new ExpectedOrder("o3", 1999)));

        assertThat(r.adjustedWallets()).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo("ana");
            assertThat(a.expectedCents()).isEqualTo(ana + 25);
            assertThat(a.actualCents()).isEqualTo(ana);
        });
        assertThat(r.mismatchedOrders()).singleElement().satisfies(o -> {
            assertThat(o.id()).isEqualTo("o3");
            assertThat(o.actualCents()).isEqualTo(2000);
        });
        assertThat(imports.check(List.of(new ExpectedWallet("ana", ana + 25)), List.of()).adjustedWallets())
                .as("a second check finds nothing left to settle").isEmpty();
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }

    @Test
    @Order(5)
    void onceFinishedTheLedgerIsOpenAndTakesNoMoreImports() {
        imports.finish();
        imports.finish();
        assertThat(imports.start()).as("already finished").isTrue();
        assertThatThrownBy(() -> imports.transactions(HISTORY)).isInstanceOf(ApiException.class).hasMessageContaining("finished");
        assertThatThrownBy(() -> imports.check(List.of(), List.of())).isInstanceOf(ApiException.class);
    }

    @Test
    @Order(6)
    void peopleKeepTheirHistoryWithItsDates() {
        List<WalletLine> lines = ledger.lines("mihai", 10);
        assertThat(lines).extracting(WalletLine::type).containsExactly(EntryType.PAYOUT_REVERSAL, EntryType.PAYMENT, EntryType.PAYOUT);
        assertThat(lines).extracting(WalletLine::balanceAfterCents).containsExactly(-500L, 500L, 2000L);
        assertThat(lines.get(2).createdAt()).isEqualTo(DAY.plusSeconds(4));
        assertThat(ledger.balanceCents("mihai")).as("a debt stays a debt").isEqualTo(-500);
    }

    @Test
    @Order(7)
    void importedOrdersGoOnLikeAnyOther() {
        ledger.release("o1");
        assertThat(ledger.balanceCents("mihai")).isEqualTo(2500);
        long before = ledger.balanceCents("ana");
        ledger.changeHold("o3", "edit:o3:1", 1800); // was made cheaper before: still editable
        assertThat(ledger.balanceCents("ana")).isEqualTo(before + 200);
        ledger.refund("o2", "refund:o2", null); // 1000 of it still with the seller
        assertThat(ledger.balanceCents("ana")).isEqualTo(before + 1200);
        assertThat(ledger.trialBalance().balanced()).isTrue();
    }

    @Test
    @Order(8)
    void theApiCarriesTheSteps() throws Exception {
        mvc.perform(post("/internal/payments/import/start").header("X-Internal-Api-Key", "test-internal-key"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.finished").value(true));
        mvc.perform(post("/internal/payments/import/transactions").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(MediaType.APPLICATION_JSON).content("[]")).andExpect(status().isConflict());
    }
}
