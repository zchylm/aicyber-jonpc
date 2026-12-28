package com.aicyber.backend.invoice.service;

import com.aicyber.backend.invoice.model.GstBreakdown;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GstCalculatorTest {
    private final GstCalculator calculator = new GstCalculator();

    @Test
    void extractsOneEleventhFromGstInclusiveComputerPrice() {
        GstBreakdown result = calculator.fromGstInclusiveTotal(234_700);

        assertEquals(213_364, result.subtotalExGstCents());
        assertEquals(21_336, result.gstCents());
        assertEquals(234_700, result.totalCents());
        assertEquals(result.totalCents(), result.subtotalExGstCents() + result.gstCents());
    }

    @Test
    void roundsToTheNearestCentWithoutFloatingPointArithmetic() {
        assertEquals(1, calculator.fromGstInclusiveTotal(6).gstCents());
        assertEquals(0, calculator.fromGstInclusiveTotal(5).gstCents());
    }

    @Test
    void rejectsNonPositiveInvoiceTotals() {
        assertThrows(IllegalArgumentException.class, () -> calculator.fromGstInclusiveTotal(0));
        assertThrows(IllegalArgumentException.class, () -> calculator.fromGstInclusiveTotal(-1));
    }

    @Test
    void reconcilesInvoiceGstForDeliveryAndSignedDiscount() {
        var rows = java.util.List.of(459800L, 269900L, 2500L, -36485L);
        long[] tax = calculator.allocateGst(rows, 63247);
        assertEquals(63247, java.util.Arrays.stream(tax).sum());
        for (int i = 0; i < tax.length; i++) {
            org.junit.jupiter.api.Assertions.assertTrue(Math.abs(tax[i] * 11 - rows.get(i)) < 11);
        }
    }

    @Test
    void allocatesTiesInLineOrderAndIncludesNegativeRemainders() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[]{1, 0},
                calculator.allocateGst(java.util.List.of(6L, 6L), 1));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[]{1, 0},
                calculator.allocateGst(java.util.List.of(11L, -1L), 1));
    }
}
