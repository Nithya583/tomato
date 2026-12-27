package com.tomato.live.dispatch;

import com.tomato.live.auth.SecurityUtils;
import com.tomato.live.dispatch.DispatchDtos.AcceptOfferResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Dispatch", description = "Rider offer acceptance and async dispatch")
public class DispatchController {

    private final DispatchService dispatchService;

    public DispatchController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept a dispatch offer (strict locking, expiry & capacity checks)")
    public ResponseEntity<AcceptOfferResponse> acceptOffer(
            @PathVariable UUID id,
            @PathVariable UUID offerId
    ) {
        return ResponseEntity.ok(dispatchService.acceptOffer(id, offerId, SecurityUtils.currentUser()));
    }
}
