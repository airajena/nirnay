package io.github.airajena.nirnay.system;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * Compares the books with the banks' own record after a run in which every case was closed. Like the checker of the
 * simulation, it knows no rule of Nirnay (docs/08 §2).
 */
final class Checker {

    private static final int MOST_CHECKS = 3;

    private record Entry(UUID posting, UUID payout, String bank, String account, long paise) {}

    /** What a bank did for one payout. */
    private static final class AtBank {
        private int payments;
        private int returns;
        private long movedPaise;
    }

    private final List<String> violations = new ArrayList<>();
    private final JdbcClient database;
    private final Http bank;

    Checker(JdbcClient database, Http bank) {
        this.database = database;
        this.bank = bank;
    }

    List<String> check(Customers customers, List<Customers.Answer> answers, long writtenOffPaise) {
        Map<String, UUID> payoutOf = database
                .sql("SELECT bank_code || ' ' || bank_reference AS reference, payout_id FROM attempt")
                .query((row, _) -> Map.entry(row.getString("reference"), row.getObject("payout_id", UUID.class)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Map<UUID, AtBank> atBank = new HashMap<>();
        for (String code : RunningSystem.BANKS) {
            readMovements(code, payoutOf, atBank);
            checkCalls(code);
        }
        atBank.forEach((payout, did) -> {
            // A payment that came back may be tried again.
            if (did.payments - did.returns > 1) {
                report("G1", "payout " + payout + " was paid " + did.payments + " times");
            }
        });
        List<Entry> entries = database.sql(
                        "SELECT posting_id, payout_id, bank_code, account, delta_paise FROM ledger_entry ORDER BY id")
                .query((row, _) -> new Entry(
                        row.getObject("posting_id", UUID.class),
                        row.getObject("payout_id", UUID.class),
                        row.getString("bank_code"),
                        row.getString("account"),
                        row.getLong("delta_paise")))
                .list();
        checkOrders(answers);
        checkBooks(entries, atBank);
        checkBalances(customers, entries);
        checkRiskLimit(entries);
        long lost = sum(entries, "LOSS");
        if (lost != writtenOffPaise) {
            report("G3", "the books show a loss of " + lost + ", but people wrote off " + writtenOffPaise);
        }
        return List.copyOf(violations);
    }

    private void readMovements(String code, Map<String, UUID> payoutOf, Map<UUID, AtBank> atBank) {
        for (JsonNode movement : bank.sure("GET", "/control/banks/" + code + "/movements", "")) {
            String reference = code + " " + movement.get("reference").stringValue();
            long paise = movement.get("amountPaise").longValue();
            UUID payout = payoutOf.get(reference);
            if (payout == null) {
                report("G2", "the bank moved " + paise + " for " + reference + ", and we do not know why");
                continue;
            }
            AtBank did = atBank.computeIfAbsent(payout, _ -> new AtBank());
            did.movedPaise += paise;
            if (paise > 0) {
                did.payments++;
            } else {
                did.returns++;
            }
        }
    }

    private void checkCalls(String code) {
        for (JsonNode calls : bank.sure("GET", "/control/banks/" + code + "/calls", "")) {
            if (calls.get("payments").intValue() > 1) {
                report("FR-20", code + " got the same attempt more than once: " + calls);
            }
            if (calls.get("checks").intValue() > MOST_CHECKS) {
                report("G5", code + " was asked too often: " + calls);
            }
        }
    }

    /** One order is one payout, however often it was sent and whatever broke in between. */
    private void checkOrders(List<Customers.Answer> answers) {
        Set<UUID> known = new HashSet<>(
                database.sql("SELECT id FROM payout").query(UUID.class).list());
        Set<UUID> answered = new HashSet<>();
        for (Customers.Answer answer : answers) {
            if (answer.payouts().size() > 1) {
                report("FR-2", answer.order() + " became several payouts: " + answer.payouts());
            }
            answered.addAll(answer.payouts());
        }
        if (!known.equals(answered)) {
            report("FR-2", "customers know " + answered.size() + " payouts, the database " + known.size());
        }
    }

    private void checkBooks(List<Entry> entries, Map<UUID, AtBank> atBank) {
        entries.stream()
                .collect(Collectors.groupingBy(Entry::posting, Collectors.summingLong(Entry::paise)))
                .forEach((posting, sum) -> {
                    if (sum != 0) {
                        report("G3", "posting " + posting + " adds up to " + sum);
                    }
                });
        Map<UUID, Map<String, Long>> books = entries.stream()
                .collect(Collectors.groupingBy(
                        Entry::payout,
                        Collectors.groupingBy(Entry::account, TreeMap::new, Collectors.summingLong(Entry::paise))));
        Set<UUID> all = new HashSet<>(books.keySet());
        all.addAll(atBank.keySet());
        for (UUID payout : all) {
            Map<String, Long> accounts = books.getOrDefault(payout, Map.of());
            AtBank did = atBank.getOrDefault(payout, new AtBank());
            if (accounts.getOrDefault("BANK", 0L) != -did.movedPaise) {
                report("G2", "payout " + payout + ": the bank moved " + did.movedPaise + ", the books say " + accounts);
            }
            if (accounts.getOrDefault("HOLD", 0L) != 0 || accounts.getOrDefault("RISK", 0L) != 0) {
                report("G7", "payout " + payout + " is not finished, and nobody works on it: " + accounts);
            }
        }
    }

    /** The balance that customers see and spend is kept apart from the ledger, for speed. */
    private void checkBalances(Customers customers, List<Entry> entries) {
        Map<UUID, String> clientOf = database
                .sql("SELECT id, client_id FROM payout")
                .query((row, _) -> Map.entry(row.getObject("id", UUID.class), row.getString("client_id")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        for (Customers.Customer customer : customers.all) {
            long charged = entries.stream()
                    .filter(entry -> entry.account().equals("CUSTOMER"))
                    .filter(entry -> customer.name().equals(clientOf.get(entry.payout())))
                    .mapToLong(Entry::paise)
                    .sum();
            long balance = database.sql("SELECT available_paise FROM account WHERE id = ?")
                    .param(customer.account())
                    .query(Long.class)
                    .single();
            if (balance != customer.balancePaise() - charged) {
                report(
                        "G2",
                        "%s had %d and was charged %d, but has %d"
                                .formatted(customer.name(), customer.balancePaise(), charged, balance));
            }
        }
    }

    /** Follows the money at risk in the order of the postings. Only refunds have to respect the limit. */
    private void checkRiskLimit(List<Entry> entries) {
        Map<String, Long> limits = database
                .sql("SELECT bank_code, limit_paise FROM bank_risk")
                .query((row, _) -> Map.entry(row.getString("bank_code"), row.getLong("limit_paise")))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Set<UUID> refunds = entries.stream()
                .filter(entry -> entry.account().equals("CUSTOMER") && entry.paise() < 0)
                .map(Entry::posting)
                .collect(Collectors.toSet());
        Map<UUID, Long> riskOf = new HashMap<>();
        Map<UUID, String> bankOf = new HashMap<>();
        for (Entry entry : entries) {
            if (!entry.account().equals("RISK")) {
                continue;
            }
            riskOf.merge(entry.payout(), entry.paise(), Long::sum);
            bankOf.put(entry.payout(), entry.bank());
            if (entry.paise() > 0 && refunds.contains(entry.posting())) {
                long used = riskOf.entrySet().stream()
                        .filter(risk -> entry.bank().equals(bankOf.get(risk.getKey())) && risk.getValue() > 0)
                        .mapToLong(Map.Entry::getValue)
                        .sum();
                if (used > limits.getOrDefault(entry.bank(), 0L)) {
                    report("G6", "a refund raised the money at risk of " + entry.bank() + " to " + used);
                }
            }
        }
    }

    private static long sum(List<Entry> entries, String account) {
        return entries.stream()
                .filter(entry -> entry.account().equals(account))
                .mapToLong(Entry::paise)
                .sum();
    }

    private void report(String guarantee, String detail) {
        violations.add(guarantee + " broken: " + detail);
    }
}
