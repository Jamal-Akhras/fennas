package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.audit.AttemptEvent;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.BudgetStore;
import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.config.Tenant;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.gateway.audit.AuditDirectory;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class BudgetReplay {

    private final GatewayConfig config;
    private final BudgetStore budgets;
    private final Set<String> tenants;
    private final Instant asOf;
    private final Map<String, Intent> open = new LinkedHashMap<>();
    // A corrected total can fit in Money even when its gross charges and later refunds do not.
    private final Map<String, BigInteger> totals = new LinkedHashMap<>();
    private int settled;

    private BudgetReplay(GatewayConfig config, BudgetStore budgets, Set<String> tenants, Instant asOf) {
        this.config = config;
        this.budgets = budgets;
        this.tenants = tenants;
        this.asOf = asOf;
    }

    record Replayed(int settled, int unfinished) {}

    static Replayed replay(
            Path directory,
            GatewayConfig config,
            BudgetStore budgets,
            Set<String> tenants,
            Instant asOf,
            List<ChargeAdjustment> adjustments)
            throws IOException {
        BudgetReplay replay = new BudgetReplay(config, budgets, tenants, asOf);
        AuditDirectory.records(directory, record -> {
            switch (record) {
                case Intent intent -> replay.intent(intent);
                case Outcome outcome -> replay.outcome(outcome);
                case ChargeAdjustment ignored -> {
                    // Only the audit log's authenticated snapshot can change financial balances.
                }
                case AttemptEvent ignored -> {
                    // Intent/outcome accounting must not count the same attempt twice.
                }
            }
        });
        replay.open.values().forEach(intent -> replay.charge(intent.tenant(), intent.reservation(), intent.time()));
        adjustments.forEach(replay::adjustment);
        replay.restore();
        return new Replayed(replay.settled, replay.open.size());
    }

    private void intent(Intent intent) {
        if (intent.decision() instanceof Decision.Allow) {
            open.put(intent.id(), intent);
        }
    }

    private void outcome(Outcome outcome) {
        Intent intent = open.remove(outcome.id());
        if (intent != null) {
            charge(intent.tenant(), outcome.cost(), outcome.time());
            settled++;
        }
    }

    private void charge(String tenantName, @Nullable Money cost, Instant at) {
        if (cost != null) {
            if (cost.isNegative()) {
                throw new IllegalArgumentException("Recorded charges and reservations must be nonnegative");
            }
            account(tenantName, cost, at);
        }
    }

    private void adjustment(ChargeAdjustment adjustment) {
        account(
                adjustment.tenant(),
                adjustment.correctedTotal().minus(adjustment.expectedCurrent()),
                adjustment.settledAt());
    }

    private void account(String tenantName, Money delta, Instant at) {
        if (!tenants.contains(tenantName)) {
            return;
        }
        Tenant tenant = config.tenants().get(tenantName);
        Budget budget = tenant == null ? null : tenant.budget();
        if (budget != null
                && delta.currency().equals(budget.limit().currency())
                && budget.period().start(at).equals(budget.period().start(asOf))) {
            totals.merge(tenantName, BigInteger.valueOf(delta.nanos()), BigInteger::add);
        }
    }

    private void restore() {
        totals.forEach((name, total) -> {
            Tenant tenant = config.tenants().get(name);
            Budget budget = tenant == null ? null : tenant.budget();
            if (budget != null) {
                budgets.restore(
                        name,
                        budget,
                        new Money(total.longValueExact(), budget.limit().currency()),
                        asOf);
            }
        });
    }
}
