package com.aicyber.backend.email.service;

import com.aicyber.backend.configurator.dto.ConfiguratorBuildRequest;
import com.aicyber.backend.configurator.dto.ConfiguratorSelection;
import com.aicyber.backend.configurator.service.ConfiguratorCatalog;
import java.util.LinkedHashMap;
import java.util.Map;
import com.aicyber.backend.email.model.EmailDraft;
import com.aicyber.backend.email.template.EmailContent;
import com.aicyber.backend.email.template.EmailTemplateFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.UUID;

@Service
public class CustomerEmailService {
    private final EmailOutboxService outbox;
    private final EmailTemplateFactory templates;
    private final String operationsRecipient;

    public CustomerEmailService(
            EmailOutboxService outbox,
            EmailTemplateFactory templates,
            @Value("${jonpc.email.operations-recipient:}") String operationsRecipient
    ) {
        this.outbox = outbox;
        this.templates = templates;
        this.operationsRecipient = operationsRecipient;
    }

    public void buildReceived(UUID requestId, ConfiguratorBuildRequest request, String reference) {
        buildReceived(requestId, request.email(), request.name(), reference, selectedParts(request.configuration()));
    }

    public void buildReceived(UUID requestId, String email, String name, String reference) {
        buildReceived(requestId, email, name, reference, Map.of());
    }

    // Resolve labels once when the validated selection is submitted. Never forward free-form answers.
    private Map<String, String> selectedParts(ConfiguratorSelection selection) {
        var catalogue = ConfiguratorCatalog.response().options();
        Map<String, String> parts = new LinkedHashMap<>();
        Map<String, String> ids = new LinkedHashMap<>();
        ids.put("CPU", selection.cpuId());
        ids.put("GPU", selection.gpuId());
        ids.put("Memory", selection.memoryId());
        ids.put("Storage", selection.storageId());
        ids.put("Motherboard", selection.motherboardId());
        ids.put("PSU", selection.psuId());
        ids.put("Case", selection.caseId());
        ids.put("Cooling", selection.coolingId());
        ids.forEach((label, id) -> catalogue.get(label.toLowerCase(java.util.Locale.ROOT)).stream()
                .filter(option -> option.id().equals(id)).findFirst()
                .ifPresent(option -> parts.put(label, option.label())));
        if ("white".equals(selection.caseColorId())) parts.put("Colour", "White");
        if ("black".equals(selection.caseColorId())) parts.put("Colour", "Black");
        return parts;
    }

    private void buildReceived(UUID requestId, String email, String name, String reference, Map<String, String> parts) {
        EmailContent customer = templates.buildReceived(name, reference, parts);
        outbox.enqueue(draft("CUSTOM_BUILD_RECEIVED", email, name, customer,
                "BUILD_REQUEST", requestId, "custom-build-received:" + requestId));

        if (operationsRecipient != null && !operationsRecipient.isBlank()) {
            EmailContent operations = templates.operationsBuildReceived(reference, name, parts);
            outbox.enqueue(draft("OPERATIONS_BUILD_ALERT", operationsRecipient, "JON. PC Operations", operations,
                    "BUILD_REQUEST", requestId, "operations-build-alert:" + requestId));
        }
    }

    public void quoteReady(UUID requestId, UUID quoteId, String email, String name, String reference,
                           long totalCents, OffsetDateTime validUntil) {
        EmailContent content = templates.quoteReady(name, reference, totalCents, validUntil);
        outbox.enqueue(draft("CUSTOM_QUOTE_READY", email, name, content,
                "CUSTOM_BUILD_QUOTE", quoteId, "custom-quote-ready:" + quoteId));
    }

    public void orderDispatched(UUID orderId, String email, String name, String orderReference,
                                String carrier, String trackingNumber) {
        EmailContent content = templates.orderDispatched(name, orderReference, carrier, trackingNumber);
        outbox.enqueue(draft("ORDER_DISPATCHED", email, name, content,
                "SALES_ORDER", orderId, "order-dispatched:" + orderId));
    }

    public void deliveryConfirmationRequested(UUID orderId, String email, String name, String orderReference,
                                               boolean pickup, OffsetDateTime autoConfirmAt) {
        EmailContent content = templates.deliveryConfirmationRequested(name, orderReference, pickup, autoConfirmAt);
        outbox.enqueue(draft("DELIVERY_CONFIRMATION_REQUESTED", email, name, content,
                "SALES_ORDER", orderId, "delivery-confirmation-requested:" + orderId));
    }

    private EmailDraft draft(String type, String recipient, String name, EmailContent content,
                             String aggregateType, UUID aggregateId, String idempotencyKey) {
        return new EmailDraft(type, recipient, name, null, content.subject(), content.text(), content.html(), null,
                aggregateType, aggregateId, idempotencyKey);
    }
}
