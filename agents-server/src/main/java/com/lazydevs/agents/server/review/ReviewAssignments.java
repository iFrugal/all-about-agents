package com.lazydevs.agents.server.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.ReviewAssignmentStore;
import com.lazydevs.agents.api.store.ReviewStore;
import com.lazydevs.agents.eval.calibration.Agreement;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Hands review items to named reviewers and measures how far reviewers agree with each other. Giving each item to
 * more than one reviewer shows whether the labels a judge is calibrated against can be trusted: if people disagree
 * with each other, a judge cannot be expected to agree with them.
 */
@Service
public class ReviewAssignments {

    public static final int MAX_PER_ITEM = 5;
    static final int SCAN = 5_000;
    public static final int SCAN_LIMIT = SCAN;

    /** {@code assigned} counts new assignments; {@code items} is how many items got at least one. */
    public record Assigned(int assigned, int items) {}

    /** Agreement of two reviewers on the items both labeled. */
    public record PairAgreement(String a, String b, int n, double agreement, double kappa) {}

    /** An item the reviewers who labeled it disagree on. */
    public record Disagreement(String itemId, String caseId, String scorer, List<String> passedBy, List<String> failedBy) {}

    /** {@code items}: items labeled by two or more reviewers; {@code agreement}: share of those where everyone agreed. */
    public record Report(int items, Double agreement, Double fleissKappa, List<PairAgreement> pairs, List<Disagreement> disagreements,
                         Map<String, Integer> assignedTo) {}

    private final ReviewStore reviews;
    private final ReviewAssignmentStore store;
    private final PlatformAudit audit;

    public ReviewAssignments(ReviewStore reviews, ReviewAssignmentStore store, PlatformAudit audit) {
        this.reviews = reviews;
        this.store = store;
        this.audit = audit;
    }

    /**
     * Gives review items to the reviewers (by their key names) so each item has {@code perItem} reviewers (assigned or
     * already labeled), least-loaded reviewer first.
     * {@code judgeKey} limits it to one judge's items; {@code limit} caps how many items are handled.
     */
    public synchronized Assigned assign(String tenant, String actor, List<String> reviewers, int perItem, String judgeKey, int limit) {
        Set<String> people = new LinkedHashSet<>();
        for (String r : reviewers == null ? List.<String>of() : reviewers) {
            if (r != null && !r.isBlank()) {
                if (r.length() > 200) throw new IllegalArgumentException("a reviewer name is limited to 200 characters");
                people.add(r.strip());
            }
        }
        if (people.isEmpty()) throw new IllegalArgumentException("name at least one reviewer");
        if (perItem < 1 || perItem > MAX_PER_ITEM) throw new IllegalArgumentException("reviewers per item must be between 1 and " + MAX_PER_ITEM);
        if (perItem > people.size()) throw new IllegalArgumentException("each item needs " + perItem + " reviewers but only " + people.size() + " were named");
        if (limit < 1 || limit > SCAN) throw new IllegalArgumentException("limit must be between 1 and " + SCAN);
        // Labeled items count too: a second reviewer on them is what measures agreement.
        List<ReviewStore.Item> open = reviews.list(tenant, null, SCAN).stream()
                .filter(i -> judgeKey == null || judgeKey.equals(i.judgeKey())).limit(limit).toList();
        Map<String, List<String>> current = store.forItems(tenant, open.stream().map(ReviewStore.Item::id).toList());
        Map<String, Integer> load = new HashMap<>(store.load(tenant));
        int added = 0, items = 0;
        for (ReviewStore.Item item : open) {
            Set<String> have = new HashSet<>(current.getOrDefault(item.id(), List.of()));
            Set<String> labeledBy = new HashSet<>();
            reviews.labels(tenant, item.id()).forEach(l -> labeledBy.add(nameOf(l.actor())));
            List<String> pick = people.stream().filter(p -> !have.contains(p) && !labeledBy.contains(p))
                    .sorted(Comparator.comparingInt((String p) -> load.getOrDefault(p, 0)).thenComparing(p -> p)).toList();
            Set<String> covered = new HashSet<>(have);
            covered.addAll(labeledBy);
            int need = Math.max(0, perItem - covered.size());
            boolean any = false;
            for (String p : pick.subList(0, Math.min(need, pick.size()))) {
                if (store.assign(tenant, item.id(), p, actor)) {
                    load.merge(p, 1, Integer::sum);
                    added++;
                    any = true;
                }
            }
            if (any) items++;
        }
        audit.record(tenant, actor, "review.assign", judgeKey == null ? "all" : judgeKey,
                Json.object().put("reviewers", people.size()).put("perItem", perItem).put("assigned", added));
        return new Assigned(added, items);
    }

    /** A label's actor is "name (key id)"; reviewers are assigned by name. */
    static String nameOf(String actor) {
        int i = actor == null ? -1 : actor.lastIndexOf(" (");
        return i < 0 ? actor : actor.substring(0, i);
    }

    /** Items given to this reviewer (by name) that they have not labeled yet, even if someone else has. */
    public List<ReviewStore.Item> mine(String tenant, String reviewer, int limit) {
        List<ReviewStore.Item> out = new ArrayList<>();
        for (String id : store.forReviewer(tenant, reviewer, SCAN)) {
            var item = reviews.find(tenant, id).orElse(null);
            if (item == null) continue;
            if (reviews.labels(tenant, id).stream().anyMatch(l -> reviewer.equals(nameOf(l.actor())))) continue;
            out.add(item);
            if (out.size() >= limit) break;
        }
        return out;
    }

    public Report agreement(String tenant, String judgeKey) {
        List<ReviewStore.Item> labeled = reviews.list(tenant, ReviewStore.Status.LABELED, SCAN).stream()
                .filter(i -> judgeKey == null || judgeKey.equals(i.judgeKey())).toList();
        List<Disagreement> disagreements = new ArrayList<>();
        List<Map<String, Boolean>> multi = new ArrayList<>();
        int unanimous = 0;
        for (ReviewStore.Item item : labeled) {
            Map<String, Boolean> votes = new TreeMap<>();
            reviews.labels(tenant, item.id()).forEach(l -> votes.put(nameOf(l.actor()), l.humanPass()));
            if (votes.size() < 2) continue;
            multi.add(votes);
            List<String> pass = votes.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).toList();
            List<String> fail = votes.entrySet().stream().filter(e -> !e.getValue()).map(Map.Entry::getKey).toList();
            if (pass.isEmpty() || fail.isEmpty()) unanimous++;
            else disagreements.add(new Disagreement(item.id(), item.caseId(), item.scorer(), pass, fail));
        }
        Map<String, List<Agreement.Pair>> pairs = new TreeMap<>();
        for (Map<String, Boolean> votes : multi) {
            List<String> who = new ArrayList<>(votes.keySet());
            for (int i = 0; i < who.size(); i++) {
                for (int j = i + 1; j < who.size(); j++) {
                    pairs.computeIfAbsent(who.get(i) + "\u0000" + who.get(j), k -> new ArrayList<>())
                            .add(new Agreement.Pair(votes.get(who.get(i)), votes.get(who.get(j))));
                }
            }
        }
        List<PairAgreement> pairRows = new ArrayList<>();
        pairs.forEach((k, v) -> {
            String[] ab = k.split("\u0000");
            Agreement a = Agreement.of(v);
            pairRows.add(new PairAgreement(ab[0], ab[1], a.n(), a.accuracy(), a.kappa()));
        });
        return new Report(multi.size(), multi.isEmpty() ? null : (double) unanimous / multi.size(), fleiss(multi), pairRows,
                disagreements.stream().limit(200).toList(), store.load(tenant));
    }

    /** Fleiss' kappa for pass/fail labels with a varying number of raters per item; null with fewer than two items. */
    static Double fleiss(List<Map<String, Boolean>> items) {
        if (items.size() < 2) return null;
        double pSum = 0, passTotal = 0, total = 0;
        for (Map<String, Boolean> v : items) {
            int n = v.size();
            long pass = v.values().stream().filter(b -> b).count();
            long fail = n - pass;
            pSum += (pass * (pass - 1) + fail * (fail - 1)) / (double) (n * (n - 1));
            passTotal += pass;
            total += n;
        }
        double pBar = pSum / items.size();
        double pp = passTotal / total;
        double pe = pp * pp + (1 - pp) * (1 - pp);
        if (pe >= 1.0) return pBar >= 1.0 ? 1.0 : 0.0;
        return (pBar - pe) / (1 - pe);
    }
}
