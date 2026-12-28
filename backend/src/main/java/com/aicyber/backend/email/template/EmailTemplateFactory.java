package com.aicyber.backend.email.template;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.text.NumberFormat;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import com.aicyber.backend.invoice.model.InvoiceLine;

@Component
public class EmailTemplateFactory {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    private final String accountUrl;
    private final String supportEmail;

    public EmailTemplateFactory(
            @Value("${jonpc.email.account-url:https://jonpc.com.au/}") String accountUrl,
            @Value("${jonpc.email.support-address:support@jonpc.com.au}") String supportEmail
    ) {
        this.accountUrl = accountUrl;
        this.supportEmail = supportEmail;
    }

    public EmailContent verification(String displayName, String verificationUrl) {
        return actionWithFallbackLink(
                "Verify your JON. PC email",
                "Verify your email",
                "Hi " + safeName(displayName) + ", verify this email address to secure your JON. PC account.",
                "Verify email",
                verificationUrl,
                "This link expires automatically. If you did not create this account, you can ignore this email."
        );
    }

    public EmailContent passwordReset(String displayName, String resetUrl) {
        return action(
                "Reset your JON. PC password",
                "Reset your password",
                "Hi " + safeName(displayName) + ", use the secure link below to choose a new password.",
                "Reset password",
                resetUrl,
                "If you did not request this, you can ignore this email."
        );
    }

    public EmailContent buildReceived(String displayName, String reference, Map<String, String> parts) {
        String intro = "Hi " + safeName(displayName) + ", we have received custom build " + reference
                + ". A JON. PC specialist will review compatibility, availability and final pricing.";
        return action("We received your JON. PC build " + reference, "Build received", intro,
                "View my orders", orderUrl(reference), "We will email you again when your quote is ready.", parts);
    }

    public EmailContent quoteReady(String displayName, String reference, long totalCents, OffsetDateTime validUntil) {
        String expiry = validUntil == null ? "" : " It is valid until " + DATE.format(validUntil.atZoneSameInstant(java.time.ZoneId.of("Australia/Melbourne"))) + ".";
        String intro = "Hi " + safeName(displayName) + ", your reviewed quote for " + reference + " is ready. "
                + "The confirmed total is " + money(totalCents) + "." + expiry;
        return action("Your JON. PC quote is ready", "Quote ready", intro,
                "Review quote", orderUrl(reference), "Sign in to review and accept the quote before payment.");
    }

    public EmailContent orderDispatched(String displayName, String orderReference, String carrier, String trackingNumber) {
        String tracking = trackingNumber == null || trackingNumber.isBlank()
                ? "Tracking will appear in My Orders when it is available."
                : "Tracking: " + trackingNumber + ".";
        String intro = "Hi " + safeName(displayName) + ", " + orderReference + " has left JON. PC with "
                + carrier + ". " + tracking;
        return action("Your JON.PC is on the way · " + orderReference, "Your JON.PC is on the way.", intro,
                "View my order", orderUrl(orderReference), "Carrier transit time begins after dispatch.");
    }

    public EmailContent deliveryConfirmationRequested(String displayName, String orderReference, boolean pickup,
                                                       OffsetDateTime autoConfirmAt) {
        String delivery = pickup ? "has been marked as collected" : "has been marked as delivered";
        String intro = "Hi " + safeName(displayName) + ", " + orderReference + " " + delivery
                + ". Please inspect your system, then confirm receipt or report a problem in My Orders.";
        String footer = "If no issue is reported, receipt is confirmed automatically after 48 hours"
                + (autoConfirmAt == null ? "." : " (on " + DATE.format(autoConfirmAt) + ").");
        return action("Please check your JON.PC · " + orderReference, "Your JON.PC has arrived.", intro,
                "Review delivery", orderUrl(orderReference), footer);
    }

    public EmailContent invoice(String displayName, String invoiceNumber, String orderReference,
                                String productName, long amountPaidCents, Long cashbackAmountCents) {
        return invoice(displayName, invoiceNumber, orderReference, productName, amountPaidCents,
                null, null, cashbackAmountCents);
    }

    public EmailContent invoice(String displayName, String invoiceNumber, String orderReference,
                                String productName, long amountPaidCents, Integer founderNumber,
                                String founderTierName, Long cashbackAmountCents) {
        return invoice(displayName, invoiceNumber, orderReference, List.of(), productName, amountPaidCents, cashbackAmountCents);
    }

    public EmailContent invoice(String displayName, String invoiceNumber, String orderReference,
                                List<InvoiceLine> lines, String fallbackName, long amountPaidCents, Long cashbackAmountCents) {
        StringBuilder items = new StringBuilder();
        StringBuilder rows = new StringBuilder();
        for (var line : lines) {
            // The existing savings block shows this adjustment once.
            if ("FOUNDER-5-OFF".equals(line.sku()) && cashbackAmountCents != null
                    && cashbackAmountCents > 0 && line.lineTotalCents() == -cashbackAmountCents) continue;
            String label = safeProductName(line.description());
            if (!"DELIVERY-MEL-METRO".equals(line.sku())) {
                label = line.quantity() + " × " + label;
                if (line.sku() != null && !line.sku().isBlank()) label += " · " + line.sku();
            }
            items.append(label).append(": ").append(money(line.lineTotalCents())).append("\n");
            rows.append(detailRow(label, money(line.lineTotalCents()), true));
        }
        if (items.isEmpty()) {
            items.append("Your JON.PC: ").append(safeProductName(fallbackName)).append("\n");
            rows.append(detailRow("Your JON.PC", safeProductName(fallbackName), true));
        }
        String founderLabel = "Founder 5% discount";
        String rewardText = cashbackAmountCents != null && cashbackAmountCents > 0
                ? founderLabel + " applied: you saved " + money(cashbackAmountCents) + "."
                : "Your paid tax invoice is attached for your records.";
        String text = "Your JON.PC is confirmed\n\n"
                + "Hi " + safeName(displayName) + ", your payment is complete and your tax invoice is attached.\n\n"
                + items
                + "Order: " + orderReference + "\n"
                + "Amount paid (GST included): " + money(amountPaidCents) + "\n"
                + "Tax invoice: " + invoiceNumber + " (attached)\n\n"
                + rewardText + "\n\n"
                + "View my order: " + orderUrl(orderReference) + "\n"
                + "We’ll keep you updated as your order progresses.\n"
                + "Questions? Reply to this email or contact " + supportEmail + ".";

        String reward = cashbackAmountCents != null && cashbackAmountCents > 0
                ? "<div style=\"margin-top:18px;padding:18px 20px;background:#effbdc;border-left:4px solid #a8e95f\">"
                    + "<div style=\"font-size:11px;font-weight:700;letter-spacing:.1em;text-transform:uppercase;color:#4f635d\">" + escape(founderLabel) + " applied</div>"
                    + "<div style=\"margin-top:5px;font-size:22px;font-weight:700;color:#0b1513\">You saved " + escape(money(cashbackAmountCents)) + "</div>"
                    + "<div style=\"margin-top:5px;font-size:13px;line-height:1.5;color:#52615e\">Already deducted from the product subtotal shown on your invoice.</div>"
                    + "</div>"
                : "";

        String body = "<div style=\"display:inline-block;padding:6px 10px;background:#e9f9d3;color:#274116;font-size:11px;font-weight:700;letter-spacing:.08em;text-transform:uppercase\">Paid</div>"
                + "<h1 style=\"margin:18px 0 10px;font-size:32px;line-height:1.12;letter-spacing:-.03em\">Your JON.PC is confirmed.</h1>"
                + "<p style=\"margin:0 0 24px;color:#52615e;font-size:16px;line-height:1.55\">Thanks, " + escape(safeName(displayName)) + ". Your payment is complete and your tax invoice is attached.</p>"
                + "<table role=\"presentation\" width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" style=\"border-collapse:collapse;background:#f5f7f6\">"
                + rows
                + detailRow("Order", orderReference, true)
                + detailRow("Amount paid · GST included", money(amountPaidCents), true)
                + detailRow("Tax invoice", invoiceNumber + " · PDF attached", false)
                + "</table>"
                + reward
                + "<a href=\"" + escape(orderUrl(orderReference)) + "\" style=\"display:inline-block;margin-top:24px;background:#0b1513;color:#fff;padding:14px 20px;text-decoration:none;font-size:14px;font-weight:700\">View my order&nbsp;&nbsp;→</a>"
                + "<p style=\"margin:18px 0 0;color:#71807d;font-size:12px;line-height:1.5\">We’ll keep you updated as your order progresses.</p>";
        return new EmailContent("Your JON.PC is confirmed · " + invoiceNumber, text, invoiceWrapper(body));
    }

    public EmailContent operationsBuildReceived(String reference, String customerName, Map<String, String> parts) {
        return simple("Custom build awaiting review: " + reference, "New custom build",
                reference + " was submitted by " + safeName(customerName) + ".",
                "Open JON. PC Operations to review the configuration and prepare a final quote.", parts);
    }

    private String partsText(Map<String, String> parts) {
        if (parts.isEmpty()) return "";
        return "\n\nRequested configuration\n" + parts.entrySet().stream()
                .map(part -> part.getKey() + ": " + part.getValue()).collect(Collectors.joining("\n"));
    }

    private String partsHtml(Map<String, String> parts) {
        if (parts.isEmpty()) return "";
        return "<table role=\"presentation\" width=\"100%\" style=\"margin-bottom:20px;border-collapse:collapse;background:#f5f7f6\">"
                + "<caption style=\"text-align:left;padding-bottom:8px;font-weight:700\">Requested configuration</caption>"
                + parts.entrySet().stream().map(part -> detailRow(part.getKey(), part.getValue(), true)).collect(Collectors.joining())
                + "</table>";
    }

    private EmailContent action(String subject, String heading, String intro, String action, String url, String footer) {
        return action(subject, heading, intro, action, url, footer, Map.of());
    }

    private EmailContent action(String subject, String heading, String intro, String action, String url, String footer,
                                Map<String, String> parts) {
        String text = heading + "\n\n" + intro + partsText(parts) + "\n\n" + action + ": " + url + "\n\n" + footer;
        String body = "<h1 style=\"margin:0 0 20px;font-size:30px;line-height:1.15\">" + escape(heading) + "</h1>"
                + "<p style=\"margin:0 0 24px;color:#40504d;line-height:1.6\">" + escape(intro) + "</p>" + partsHtml(parts)
                + "<a href=\"" + escape(url) + "\" style=\"display:inline-block;background:#bdf278;color:#07100e;"
                + "padding:14px 20px;text-decoration:none;font-weight:700\">" + escape(action) + "</a>"
                + "<p style=\"margin:24px 0 0;color:#71807d;font-size:13px;line-height:1.5\">" + escape(footer) + "</p>";
        return new EmailContent(subject, text, wrapper(body));
    }

    private EmailContent actionWithFallbackLink(String subject, String heading, String intro,
                                                String action, String url, String footer) {
        String text = heading + "\n\n" + intro + "\n\n" + action + ": " + url + "\n\n" + footer;
        String body = "<h1 style=\"margin:0 0 20px;font-size:30px;line-height:1.15\">" + escape(heading) + "</h1>"
                + "<p style=\"margin:0 0 24px;color:#40504d;line-height:1.6\">" + escape(intro) + "</p>"
                + "<a href=\"" + escape(url) + "\" style=\"display:inline-block;background:#bdf278;color:#07100e;"
                + "padding:14px 20px;text-decoration:none;font-weight:700\">" + escape(action) + "</a>"
                + "<p style=\"margin:20px 0 7px;color:#71807d;font-size:12px;line-height:1.5\">If the button doesn’t work, copy this link into your browser.</p>"
                + "<div style=\"padding:11px 12px;background:#f3f6f4;color:#40504d;font-size:11px;line-height:1.5;word-break:break-all\">" + escape(url) + "</div>"
                + "<p style=\"margin:20px 0 0;color:#71807d;font-size:13px;line-height:1.5\">" + escape(footer) + "</p>";
        return new EmailContent(subject, text, wrapper(body));
    }

    private EmailContent simple(String subject, String heading, String intro, String footer, Map<String, String> parts) {
        String text = heading + "\n\n" + intro + partsText(parts) + "\n\n" + footer;
        String body = "<h1 style=\"margin:0 0 20px;font-size:30px;line-height:1.15\">" + escape(heading) + "</h1>"
                + "<p style=\"margin:0 0 18px;color:#40504d;line-height:1.6\">" + escape(intro) + "</p>" + partsHtml(parts)
                + "<p style=\"margin:0;color:#71807d;font-size:13px;line-height:1.5\">" + escape(footer) + "</p>";
        return new EmailContent(subject, text, wrapper(body));
    }

    private String wrapper(String body) {
        return "<!doctype html><html><head><meta charset=\"UTF-8\"></head><body style=\"margin:0;background:#eef3f1;font-family:Arial,sans-serif;color:#0b1513\">"
                + "<div style=\"max-width:620px;margin:0 auto;padding:36px 18px\">"
                + "<div style=\"margin-bottom:18px;font-weight:700;letter-spacing:.12em\">JON. PC</div>"
                + "<div style=\"background:#fff;border-top:4px solid #bdf278;padding:32px\">" + body + "</div>"
                + "<div style=\"padding-top:16px;color:#71807d;font-size:12px\">AI CYBER AUSTRALIA PTY LTD</div>"
                + "</div></body></html>";
    }

    private String invoiceWrapper(String body) {
        return "<!doctype html><html><head><meta charset=\"UTF-8\"></head><body style=\"margin:0;background:#eef3f1;font-family:Arial,sans-serif;color:#0b1513\">"
                + "<div style=\"max-width:600px;margin:0 auto;padding:28px 16px\">"
                + "<div style=\"background:#0b1513;padding:24px 28px;color:#fff\">"
                + "<div style=\"font-size:18px;font-weight:700;letter-spacing:.14em\">JON. PC</div>"
                + "<div style=\"margin-top:8px;color:#9eaaa7;font-size:10px;letter-spacing:.12em;text-transform:uppercase\">Order confirmation</div>"
                + "</div>"
                + "<div style=\"background:#fff;border-top:4px solid #bdf278;padding:32px 28px\">" + body + "</div>"
                + "<div style=\"padding:18px 4px 0;color:#71807d;font-size:12px;line-height:1.6\">"
                + "Questions? Reply to this email or contact <a href=\"mailto:" + escape(supportEmail) + "\" style=\"color:#40504d\">" + escape(supportEmail) + "</a>.<br>"
                + "AI CYBER AUSTRALIA PTY LTD · ABN 22 689 546 450"
                + "</div></div></body></html>";
    }

    private String detailRow(String label, String value, boolean border) {
        return "<tr><td style=\"padding:15px 18px;color:#71807d;font-size:12px;" + (border ? "border-bottom:1px solid #dfe5e2;" : "") + "\">" + escape(label) + "</td>"
                + "<td align=\"right\" style=\"padding:15px 18px;color:#0b1513;font-size:13px;font-weight:700;" + (border ? "border-bottom:1px solid #dfe5e2;" : "") + "\">" + escape(value) + "</td></tr>";
    }

    private String money(long cents) {
        NumberFormat format = NumberFormat.getCurrencyInstance(new Locale("en", "AU"));
        return format.format(cents / 100.0);
    }

    private String orderUrl(String orderReference) {
        String separator = accountUrl.contains("?") ? "&" : "?";
        return accountUrl + separator + "open=orders&order="
                + URLEncoder.encode(orderReference, StandardCharsets.UTF_8);
    }

    private String safeName(String value) {
        return value == null || value.isBlank() ? "there" : value.trim();
    }

    private String safeProductName(String value) {
        return value == null || value.isBlank() ? "Your JON.PC" : value.trim();
    }

    private String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
