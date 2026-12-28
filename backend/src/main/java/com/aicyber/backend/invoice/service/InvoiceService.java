package com.aicyber.backend.invoice.service;

import com.aicyber.backend.invoice.config.InvoiceBusinessDetails;
import com.aicyber.backend.invoice.email.InvoiceEmailSender;
import com.aicyber.backend.invoice.model.GstBreakdown;
import com.aicyber.backend.invoice.model.InvoiceLine;
import com.aicyber.backend.invoice.model.InvoiceSource;
import com.aicyber.backend.invoice.model.SalesInvoice;
import com.aicyber.backend.invoice.repository.InvoiceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class InvoiceService {
    private static final ZoneId MELBOURNE = ZoneId.of("Australia/Melbourne");
    private static final int GST_RATE_BASIS_POINTS = 1000;
    private static final String FOUNDER_TERMS =
            "Founder 5% Discount applied to the product subtotal before payment. Delivery is excluded.";

    private final InvoiceRepository repository;
    private final GstCalculator gstCalculator;
    private final InvoicePdfRenderer pdfRenderer;
    private final InvoiceBusinessDetails business;
    private final InvoiceEmailSender emailSender;

    public InvoiceService(
            InvoiceRepository repository,
            GstCalculator gstCalculator,
            InvoicePdfRenderer pdfRenderer,
            InvoiceBusinessDetails business,
            InvoiceEmailSender emailSender
    ) {
        this.repository = repository;
        this.gstCalculator = gstCalculator;
        this.pdfRenderer = pdfRenderer;
        this.business = business;
        this.emailSender = emailSender;
    }

    @Transactional
    public SalesInvoice issueForSuccessfulPayment(UUID orderId, UUID paymentId) {
        SalesInvoice existing = repository.findByOrder(orderId).orElse(null);
        if (existing != null) {
            if (!existing.paymentId().equals(paymentId)) {
                throw new IllegalStateException("Order already has an invoice for another payment");
            }
            return existing;
        }

        InvoiceSource source = repository.sourceForIssue(orderId, paymentId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice source payment was not found"));
        validateSource(source);

        OffsetDateTime issuedAt = OffsetDateTime.now(MELBOURNE);
        String invoiceNumber = repository.nextInvoiceNumber(issuedAt.getYear());
        GstBreakdown amounts = gstCalculator.fromGstInclusiveTotal(source.paymentAmountCents());
        List<InvoiceRepository.OrderSystemLine> systemLines = repository.systemLines(orderId);
        record Item(String sku, String description, int quantity, long gross) {}
        List<Item> items = new ArrayList<>();
        if (systemLines.isEmpty()) {
            items.add(new Item(source.systemSku(),
                    source.systemName() == null ? description(source.direction()) : source.systemName(),
                    1, source.productSubtotalCents()));
        } else {
            long lineTotal = systemLines.stream().mapToLong(InvoiceRepository.OrderSystemLine::lineTotalCents).sum();
            if (lineTotal != source.productSubtotalCents())
                throw new IllegalStateException("Shopping bag total does not match the successful payment");
            for (var item : systemLines) {
                items.add(new Item(item.sku(), item.name(), item.quantity(), item.lineTotalCents()));
            }
        }
        if (source.shippingFeeCents() > 0) {
            items.add(new Item("DELIVERY-MEL-METRO", "Melbourne metro delivery", 1, source.shippingFeeCents()));
        }
        if (source.discountCents() > 0) {
            items.add(new Item("FOUNDER-5-OFF", "Founder 5% Discount", 1, -source.discountCents()));
        }
        if (items.stream().mapToLong(Item::gross).sum() != source.paymentAmountCents()) {
            throw new IllegalStateException("Invoice lines do not match the successful payment");
        }
        long[] gst = gstCalculator.allocateGst(items.stream().map(Item::gross).toList(), amounts.gstCents());
        List<InvoiceLine> lines = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            long unitExGst = java.math.BigDecimal.valueOf(item.gross() - gst[i])
                    .divide(java.math.BigDecimal.valueOf(item.quantity()), 0, java.math.RoundingMode.HALF_UP)
                    .longValueExact();
            lines.add(new InvoiceLine(UUID.randomUUID(), i + 1, item.sku(), item.description(),
                    item.quantity(), unitExGst, GST_RATE_BASIS_POINTS, gst[i], item.gross(), true));
        }
        SalesInvoice draft = invoice(
                source, invoiceNumber, issuedAt, amounts, lines, null, null
        );
        byte[] pdf = pdfRenderer.render(draft);
        SalesInvoice issued = invoice(
                source, invoiceNumber, issuedAt, amounts, lines, pdf, sha256(pdf)
        );
        var attempt = repository.create(issued);
        emailSender.prepare(issued, attempt.id());
        return issued;
    }

    public SalesInvoice ownedInvoice(UUID invoiceId, UUID userId) {
        return repository.findOwned(invoiceId, userId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice was not found for this account"));
    }

    public SalesInvoice invoice(UUID invoiceId) {
        return repository.findById(invoiceId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice was not found"));
    }

    public Optional<SalesInvoice> invoiceForOrder(UUID orderId) {
        return repository.findByOrder(orderId);
    }

    private SalesInvoice invoice(
            InvoiceSource source,
            String invoiceNumber,
            OffsetDateTime issuedAt,
            GstBreakdown amounts,
            List<InvoiceLine> lines,
            byte[] pdf,
            String sha256
    ) {
        return new SalesInvoice(
                UUID.randomUUID(), source.orderId(), source.paymentId(), source.userId(), invoiceNumber,
                "TAX_INVOICE", "ISSUED", source.orderReference(), source.paymentReference(),
                business.legalName(), business.tradingName(), business.abn(), business.address(),
                business.email(), business.phone(), source.buyerName(), source.buyerEmail(),
                source.buyerCustomerReference(), source.buyerLocation(), null, source.paymentCurrency(), amounts.subtotalExGstCents(),
                amounts.gstCents(), amounts.totalCents(), amounts.totalCents(), issuedAt,
                source.founderNumber(), source.founderTierName(), source.founderCashbackAmountCents(),
                source.founderNumber() == null ? null : FOUNDER_TERMS, lines, pdf, sha256
        );
    }

    private void validateSource(InvoiceSource source) {
        if (!"SUCCEEDED".equals(source.paymentStatus())) {
            throw new IllegalStateException("A tax invoice can only be issued for a successful payment");
        }
        if (!"PAID".equals(source.orderStatus())) {
            throw new IllegalStateException("A tax invoice can only be issued for a paid order");
        }
        if (source.orderAmountCents() != source.paymentAmountCents()) {
            throw new IllegalStateException("Payment amount does not match the sales order");
        }
        if (!source.orderCurrency().equals(source.paymentCurrency()) || !"AUD".equals(source.paymentCurrency())) {
            throw new IllegalStateException("Invoice currency must match the AUD sales order and payment");
        }
        if (source.buyerName() == null || source.buyerName().isBlank()) {
            throw new IllegalStateException("Buyer identity is required for the tax invoice");
        }
        if (source.buyerEmail() == null || source.buyerEmail().isBlank()) {
            throw new IllegalStateException("Buyer email is required for the tax invoice");
        }
        if (source.buyerCustomerReference() == null || source.buyerCustomerReference().isBlank()) {
            throw new IllegalStateException("Customer ID is required for the tax invoice");
        }
    }

    private String description(String direction) {
        if (direction == null || direction.isBlank()) return "JON. PC custom computer system";
        String normalized = direction.trim().toLowerCase(Locale.ROOT);
        return "JON. PC " + Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1) + " custom computer system";
    }

    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }
}
