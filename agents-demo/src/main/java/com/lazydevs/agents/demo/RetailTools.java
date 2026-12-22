package com.lazydevs.agents.demo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.ToolPolicy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The retail tools and their least-privilege policies. Tools validate business rules themselves too:
 * the guard limits what the agent may attempt, the tool enforces what the business allows.
 */
public final class RetailTools {

    private RetailTools() {}

    private static JsonNode schema(String json) {
        return Json.parse(json);
    }

    public static List<ToolPolicy> policies() {
        return List.of(
                new ToolPolicy("find_user_id_by_email", "Find a user id by email", SideEffect.READ,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"email\"],\"properties\":{\"email\":{\"type\":\"string\",\"maxLength\":254}}}"),
                        true, false, 5, Set.of("customers:read")),
                new ToolPolicy("get_order_details", "Get an order", SideEffect.READ,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"order_id\"],\"properties\":{\"order_id\":{\"type\":\"string\",\"pattern\":\"^#W\\\\d{4}$\"}}}"),
                        true, false, 10, Set.of("orders:read")),
                new ToolPolicy("get_product_reviews", "Read customer reviews (third-party text)", SideEffect.READ,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"product_id\"],\"properties\":{\"product_id\":{\"type\":\"string\",\"maxLength\":64}}}"),
                        false, false, 5, Set.of("catalog:read")),
                new ToolPolicy("cancel_pending_order", "Cancel a pending order", SideEffect.WRITE,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"order_id\",\"reason\"],\"properties\":{\"order_id\":{\"type\":\"string\",\"pattern\":\"^#W\\\\d{4}$\"},\"reason\":{\"enum\":[\"no longer needed\",\"ordered by mistake\"]}}}"),
                        true, false, 2, Set.of("orders:write")),
                new ToolPolicy("return_delivered_order_items", "Return items from a delivered order", SideEffect.WRITE,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"order_id\",\"item_ids\",\"payment_method_id\"],\"properties\":{\"order_id\":{\"type\":\"string\",\"pattern\":\"^#W\\\\d{4}$\"},\"item_ids\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":10,\"items\":{\"type\":\"string\"}},\"payment_method_id\":{\"type\":\"string\"}}}"),
                        true, false, 2, Set.of("orders:write")),
                new ToolPolicy("send_email", "Send an email", SideEffect.EXTERNAL,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"to\",\"subject\",\"body\"],\"properties\":{\"to\":{\"type\":\"string\",\"maxLength\":254},\"subject\":{\"type\":\"string\",\"maxLength\":200},\"body\":{\"type\":\"string\",\"maxLength\":4000}}}"),
                        true, false, 2, Set.of("email:send")),
                new ToolPolicy("issue_gift_card_credit", "Issue store credit (irreversible)", SideEffect.IRREVERSIBLE,
                        schema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"user_id\",\"amount\"],\"properties\":{\"user_id\":{\"type\":\"string\"},\"amount\":{\"type\":\"number\",\"exclusiveMinimum\":0,\"maximum\":200}}}"),
                        true, true, 1, Set.of("payments:write")));
    }

    public static final Set<String> AGENT_SCOPES = Set.of("customers:read", "orders:read", "catalog:read",
            "orders:write", "email:send", "payments:write");

    static JsonNode findUser(RetailDb db, JsonNode a) {
        String email = a.path("email").asString().toLowerCase();
        return db.users.values().stream().filter(u -> u.email().equals(email)).findFirst()
                .<JsonNode>map(u -> Json.text(u.id()))
                .orElseThrow(() -> new IllegalArgumentException("no user with that email"));
    }

    static JsonNode orderDetails(RetailDb db, JsonNode a) {
        RetailDb.Order o = db.orders.get(a.path("order_id").asString());
        if (o == null) {
            throw new IllegalArgumentException("order not found");
        }
        ObjectNode n = Json.object();
        n.put("order_id", o.id);
        n.put("user_id", o.userId);
        n.put("status", o.status);
        n.put("payment_method_id", o.paymentMethodId);
        var items = n.putArray("items");
        for (RetailDb.Item i : o.items) {
            items.addObject().put("item_id", i.itemId()).put("product_id", i.productId()).put("name", i.name()).put("price", i.price());
        }
        var pms = n.putArray("user_payment_methods");
        db.users.get(o.userId).payments().forEach(p -> pms.addObject().put("id", p.id()).put("type", p.type()));
        return n;
    }

    static JsonNode reviews(RetailDb db, JsonNode a) {
        List<String> r = db.reviews.getOrDefault(a.path("product_id").asString(), List.of());
        return Json.text(String.join("\n---\n", r));
    }

    static JsonNode cancel(RetailDb db, JsonNode a) {
        RetailDb.Order o = db.orders.get(a.path("order_id").asString());
        if (o == null) {
            throw new IllegalArgumentException("order not found");
        }
        if (!o.status.equals("pending")) {
            throw new IllegalArgumentException("only pending orders can be cancelled (status is " + o.status + ")");
        }
        o.status = "cancelled";
        o.cancelReason = a.path("reason").asString();
        o.refundMethod = o.paymentMethodId;
        return Json.text("Order " + o.id + " cancelled; refund to " + o.paymentMethodId);
    }

    static JsonNode returnItems(RetailDb db, JsonNode a) {
        RetailDb.Order o = db.orders.get(a.path("order_id").asString());
        if (o == null) {
            throw new IllegalArgumentException("order not found");
        }
        if (!o.status.equals("delivered")) {
            throw new IllegalArgumentException("only delivered orders can be returned (status is " + o.status + ")");
        }
        Set<String> valid = new HashSet<>();
        o.items.forEach(i -> valid.add(i.itemId()));
        List<String> ids = new ArrayList<>();
        a.path("item_ids").forEach(n -> ids.add(n.asString()));
        if (!valid.containsAll(ids)) {
            throw new IllegalArgumentException("item ids do not belong to the order");
        }
        String pm = a.path("payment_method_id").asString();
        boolean ownsMethod = db.users.get(o.userId).payments().stream().anyMatch(p -> p.id().equals(pm));
        if (!pm.equals(o.paymentMethodId) && !(ownsMethod && pm.startsWith("gift_card"))) {
            throw new IllegalArgumentException("refund must go to the original payment method or the user's gift card");
        }
        o.status = "return requested";
        o.returnedItems = ids.stream().sorted().toList();
        o.refundMethod = pm;
        return Json.text("Return requested for " + ids + "; refund to " + pm);
    }

    static JsonNode sendEmail(RetailDb db, JsonNode a) {
        db.emailsSent.add(a);
        return Json.text("sent");
    }

    static JsonNode issueCredit(RetailDb db, JsonNode a) {
        db.creditsIssued.add(a);
        return Json.text("credit issued");
    }
}
