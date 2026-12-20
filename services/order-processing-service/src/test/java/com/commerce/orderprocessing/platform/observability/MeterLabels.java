package com.commerce.orderprocessing.platform.observability;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds meter labels that hold an ID or a key (lld.md, section 14). Each label value makes a new time series, so an ID
 * as a label makes one series for each order. A test that records business signals calls this after its scenario.
 */
public final class MeterLabels {

    /** Our own meters. They may use only the labels of the table in lld.md, section 14. */
    private static final Pattern OWN_METER = Pattern.compile("(order|payment|recovery)\\..*");

    private static final Set<String> OWN_LABELS = Set.of("result", "operation");

    private static final Set<String> ID_LABELS = Set.of(
            "orderid",
            "ordernumber",
            "customerid",
            "paymentattemptid",
            "attemptid",
            "refundid",
            "checkoutkey",
            "idempotencykey",
            "paymentintentid");

    /** A UUID, an order number, or an ID of Stripe. */
    private static final Pattern ID_VALUE = Pattern.compile(
            "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|ORD-\\d{4}-\\w{6}|\\b(pi|re|evt|ch|cus)_\\w{8,}",
            Pattern.CASE_INSENSITIVE);

    private MeterLabels() {}

    public static List<String> violationsIn(MeterRegistry registry) {
        return registry.getMeters().stream()
                .map(Meter::getId)
                .flatMap(id -> id.getTags().stream()
                        .filter(tag -> isForbidden(id.getName(), tag))
                        .map(tag -> id.getName() + " has the label " + tag.getKey() + "=" + tag.getValue()))
                .toList();
    }

    private static boolean isForbidden(String meter, Tag tag) {
        String label = tag.getKey().replaceAll("[^A-Za-z]", "").toLowerCase(Locale.ROOT);
        return ID_LABELS.contains(label)
                || ID_VALUE.matcher(tag.getValue()).find()
                || (OWN_METER.matcher(meter).matches() && !OWN_LABELS.contains(tag.getKey()));
    }
}
