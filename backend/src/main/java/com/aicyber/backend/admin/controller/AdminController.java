package com.aicyber.backend.admin.controller;

import com.aicyber.backend.admin.dto.AdminOrderDetailResponse;
import com.aicyber.backend.admin.dto.AdminOrderQueue;
import com.aicyber.backend.admin.dto.AdminInvoiceActionResponse;
import com.aicyber.backend.admin.dto.AdminOrderSummaryResponse;
import com.aicyber.backend.admin.dto.AdminOverviewResponse;
import com.aicyber.backend.admin.dto.AdminPageResponse;
import com.aicyber.backend.admin.dto.AdminRewardSnapshotResponse;
import com.aicyber.backend.admin.service.AdminInvoiceService;
import com.aicyber.backend.admin.service.AdminOrderService;
import com.aicyber.backend.admin.service.AdminOverviewService;
import com.aicyber.backend.admin.service.AdminRewardService;
import com.aicyber.backend.invoice.model.SalesInvoice;
import com.aicyber.backend.payment.dto.AdminBankTransferReviewResponse;
import com.aicyber.backend.payment.dto.BankTransferResponse;
import com.aicyber.backend.payment.dto.ConfirmBankTransferRequest;
import com.aicyber.backend.payment.dto.RejectBankTransferRequest;
import com.aicyber.backend.payment.service.AdminBankTransferService;
import com.aicyber.backend.payment.service.BankTransferWorkflowService;
import com.aicyber.backend.order.dto.OrderFulfilmentResponse;
import com.aicyber.backend.order.service.OrderFulfilmentService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.List;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final AdminOverviewService overviewService;
    private final AdminOrderService orderService;
    private final AdminRewardService rewardService;
    private final AdminInvoiceService invoiceService;
    private final AdminBankTransferService bankTransferService;
    private final BankTransferWorkflowService bankTransferWorkflowService;
    private final OrderFulfilmentService fulfilmentService;

    public AdminController(
            AdminOverviewService overviewService,
            AdminOrderService orderService,
            AdminRewardService rewardService,
            AdminInvoiceService invoiceService,
            AdminBankTransferService bankTransferService,
            BankTransferWorkflowService bankTransferWorkflowService,
            OrderFulfilmentService fulfilmentService
    ) {
        this.overviewService = overviewService;
        this.orderService = orderService;
        this.rewardService = rewardService;
        this.invoiceService = invoiceService;
        this.bankTransferService = bankTransferService;
        this.bankTransferWorkflowService = bankTransferWorkflowService;
        this.fulfilmentService = fulfilmentService;
    }

    @GetMapping("/overview")
    public AdminOverviewResponse overview() {
        return overviewService.overview();
    }

    @GetMapping("/orders")
    public AdminPageResponse<AdminOrderSummaryResponse> orders(
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "ALL") AdminOrderQueue queue
    ) {
        return orderService.search(query, status, page, size, queue);
    }

    @GetMapping("/orders/{orderId}")
    public AdminOrderDetailResponse order(@PathVariable UUID orderId) {
        try {
            return orderService.detail(orderId);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    @PostMapping("/orders/{orderId}/dispatch")
    public OrderFulfilmentResponse dispatch(
            @PathVariable UUID orderId,
            @org.springframework.web.bind.annotation.RequestBody DispatchRequest request
    ) {
        return fulfilmentService.dispatch(orderId, request.carrier(), request.trackingNumber());
    }

    @PostMapping("/orders/{orderId}/delivered")
    public OrderFulfilmentResponse delivered(
            @PathVariable UUID orderId,
            @org.springframework.web.bind.annotation.RequestBody DeliveredRequest request
    ) {
        return fulfilmentService.deliver(orderId, request.deliveredAt());
    }

    @PostMapping("/orders/{orderId}/resolve-delivery-issue")
    public OrderFulfilmentResponse resolveDeliveryIssue(@PathVariable UUID orderId) {
        return fulfilmentService.resolveIssue(orderId);
    }

    @GetMapping("/rewards")
    public AdminRewardSnapshotResponse rewards() {
        return rewardService.snapshot();
    }

    @GetMapping("/bank-transfers")
    public List<AdminBankTransferReviewResponse> bankTransfers() {
        return bankTransferService.reviewQueue();
    }

    @PostMapping("/bank-transfers/{paymentId}/confirm")
    public BankTransferResponse confirmBankTransfer(
            Authentication authentication,
            @PathVariable UUID paymentId,
            @org.springframework.web.bind.annotation.RequestBody ConfirmBankTransferRequest request
    ) {
        try {
            return bankTransferWorkflowService.confirm(
                    UUID.fromString(authentication.getName()), paymentId,
                    request.bankTransactionReference(), request.bankReceivedAt(), request.reviewNote()
            );
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @PostMapping("/bank-transfers/{paymentId}/reject")
    public BankTransferResponse rejectBankTransfer(
            Authentication authentication,
            @PathVariable UUID paymentId,
            @org.springframework.web.bind.annotation.RequestBody RejectBankTransferRequest request
    ) {
        try {
            return bankTransferWorkflowService.reject(
                    UUID.fromString(authentication.getName()), paymentId, request.reviewNote()
            );
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
        }
    }

    @GetMapping(value = "/invoices/{invoiceId}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> invoicePdf(Authentication authentication, @PathVariable UUID invoiceId) {
        try {
            SalesInvoice invoice = invoiceService.download(UUID.fromString(authentication.getName()), invoiceId);
            ContentDisposition disposition = ContentDisposition.attachment()
                    .filename(invoice.invoiceNumber() + ".pdf", StandardCharsets.UTF_8)
                    .build();
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                    .header("X-Content-Type-Options", "nosniff")
                    .body(invoice.pdfContent());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    @PostMapping("/invoices/{invoiceId}/resend")
    public AdminInvoiceActionResponse resendInvoice(Authentication authentication, @PathVariable UUID invoiceId) {
        try {
            return invoiceService.resend(UUID.fromString(authentication.getName()), invoiceId);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    public record DispatchRequest(String carrier, String trackingNumber) {}

    public record DeliveredRequest(OffsetDateTime deliveredAt) {}

}
