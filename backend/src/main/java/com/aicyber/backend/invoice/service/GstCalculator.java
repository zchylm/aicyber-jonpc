package com.aicyber.backend.invoice.service;

import com.aicyber.backend.invoice.model.GstBreakdown;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import java.math.RoundingMode;

@Component
public class GstCalculator {
    private static final BigDecimal GST_INCLUSIVE_DIVISOR = BigDecimal.valueOf(11);

    public GstBreakdown fromGstInclusiveTotal(long totalCents) {
        if (totalCents <= 0) throw new IllegalArgumentException("Invoice total must be positive");
        long gstCents = BigDecimal.valueOf(totalCents)
                .divide(GST_INCLUSIVE_DIVISOR, 0, RoundingMode.HALF_UP)
                .longValueExact();
        return new GstBreakdown(totalCents - gstCents, gstCents, totalCents);
    }

    // All items, delivery and the signed discount share the same GST rate.
    // Distribute remaining cents to the largest fractional parts, in line order on ties.
    long[] allocateGst(List<Long> totals, long invoiceGst) {
        long[] cents = totals.stream().mapToLong(total -> Math.floorDiv(total, 11L)).toArray();
        long remaining = invoiceGst - java.util.Arrays.stream(cents).sum();
        if (remaining < 0 || remaining > totals.size()) {
            throw new IllegalArgumentException("Invoice GST does not match the lines");
        }
        IntStream.range(0, totals.size()).boxed()
                .sorted(Comparator.comparingLong((Integer i) -> Math.floorMod(totals.get(i), 11L)).reversed())
                .limit(remaining)
                .forEachOrdered(i -> cents[i]++);
        return cents;
    }
}
