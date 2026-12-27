package com.tomato.live.support;

import com.tomato.live.auth.SecurityUtils;
import com.tomato.live.support.SupportDtos.AskSupportRequest;
import com.tomato.live.support.SupportDtos.AskSupportResponse;
import com.tomato.live.support.SupportDtos.SupportInteractionSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/support")
@Tag(name = "AI Support", description = "Database-grounded customer support and operational delay classification")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask customer support about an order using real database status, location, and ETA")
    public ResponseEntity<AskSupportResponse> ask(@Valid @RequestBody AskSupportRequest request) {
        return ResponseEntity.ok(supportService.ask(request, SecurityUtils.currentUser()));
    }

    @GetMapping("/orders/{orderId}/interactions")
    @Operation(summary = "List recorded support interactions and delay classifications for an order")
    public ResponseEntity<List<SupportInteractionSummary>> getOrderInteractions(@PathVariable UUID orderId) {
        return ResponseEntity.ok(supportService.getInteractionsForOrder(orderId, SecurityUtils.currentUser()));
    }
}
