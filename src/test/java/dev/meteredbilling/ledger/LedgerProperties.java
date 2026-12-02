package dev.meteredbilling.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.meteredbilling.shared.money.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Drives the posting rules with random sequences of issues, partial payments and voids, and
 * checks the books after every step. The database repeats the balance check at commit
 * (LedgerIT, LedgerStormIT); this pins the rules themselves.
 */
class LedgerProperties {

    private static final Currency EUR = Currency.getInstance("EUR");

    /** An operation: kind 0 issues an invoice, 1 pays part of one, 2 voids one; a and b pick targets and amounts. */
    record Op(int kind, int a, int b) {
    }

    @Provide
    Arbitrary<List<Op>> operations() {
        Arbitrary<Op> op = Arbitraries.integers().between(0, 2).flatMap(kind ->
                Arbitraries.integers().between(0, 1_000_000).tuple2().map(t -> new Op(kind, t.get1(), t.get2())));
        return op.list().ofMinSize(1).ofMaxSize(60);
    }

    private static final class Invoice {
        final Money total;
        Money paid = Money.zero(EUR);
        boolean voided;

        Invoice(Money total) {
            this.total = total;
        }

        Money outstanding() {
            return voided ? Money.zero(EUR) : total.minus(paid);
        }
    }

    @Property(tries = 500)
    void theBooksBalanceAndReceivableIsWhatIsOwed(@ForAll("operations") List<Op> ops) {
        List<Invoice> invoices = new ArrayList<>();
        List<JournalLine> journal = new ArrayList<>();

        for (Op op : ops) {
            List<JournalLine> entry = null;
            switch (op.kind()) {
                case 0 -> {
                    Invoice invoice = new Invoice(Money.of(BigDecimal.valueOf(op.a() + 1L, 2), EUR));
                    invoices.add(invoice);
                    entry = PostingRules.invoiceIssued(invoice.total);
                }
                case 1 -> {
                    List<Invoice> payable = invoices.stream().filter(i -> i.outstanding().isPositive()).toList();
                    if (!payable.isEmpty()) {
                        Invoice invoice = payable.get(op.a() % payable.size());
                        long outstandingCents = invoice.outstanding().amount().movePointRight(2).longValueExact();
                        Money amount = Money.of(BigDecimal.valueOf(1 + op.b() % outstandingCents, 2), EUR);
                        invoice.paid = invoice.paid.plus(amount);
                        entry = PostingRules.paymentReceived(amount);
                    }
                }
                default -> {
                    List<Invoice> voidable = invoices.stream().filter(i -> !i.voided && i.paid.isZero()).toList();
                    if (!voidable.isEmpty()) {
                        Invoice invoice = voidable.get(op.a() % voidable.size());
                        invoice.voided = true;
                        entry = PostingRules.invoiceVoided(invoice.total);
                    }
                }
            }
            if (entry == null) {
                continue;
            }
            assertThat(net(entry, null)).as("each entry balances").isZero();
            journal.addAll(entry);

            Money owed = Money.sum(invoices.stream().map(Invoice::outstanding).toList(), EUR);
            BigDecimal receivable = net(journal, LedgerAccount.ACCOUNTS_RECEIVABLE);
            BigDecimal revenue = net(journal, LedgerAccount.REVENUE).negate();
            BigDecimal cash = net(journal, LedgerAccount.CASH);

            assertThat(net(journal, null)).as("trial balance").isZero();
            assertThat(receivable).as("receivable equals what is owed").isEqualByComparingTo(owed.amount());
            assertThat(receivable).as("receivable = revenue - cash").isEqualByComparingTo(revenue.subtract(cash));
            assertThat(receivable.signum()).as("nobody owes a negative amount").isNotNegative();
        }
    }

    /** Debits minus credits, over one ledger account or (null) all of them. */
    private static BigDecimal net(List<JournalLine> lines, LedgerAccount account) {
        BigDecimal net = BigDecimal.ZERO;
        for (JournalLine line : lines) {
            if (account == null || line.account() == account) {
                BigDecimal amount = line.amount().amount();
                net = line.side() == Side.DEBIT ? net.add(amount) : net.subtract(amount);
            }
        }
        return net;
    }
}
