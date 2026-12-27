package com.tomato.live.rider;

import com.tomato.live.auth.SecurityUtils;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.rider.RiderDtos.LocationUpdateResponse;
import com.tomato.live.rider.RiderDtos.RiderOfferResponse;
import com.tomato.live.rider.RiderDtos.RiderProfileResponse;
import com.tomato.live.rider.RiderDtos.UpdateLocationRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider profile, live GPS location updates, and dispatch offers")
public class RiderController {

    private final RiderService riderService;

    public RiderController(RiderService riderService) {
        this.riderService = riderService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Update rider GPS location (recommended every 5s; indexed in Redis GEO)")
    public ResponseEntity<LocationUpdateResponse> updateLocation(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateLocationRequest request
    ) {
        return ResponseEntity.ok(riderService.updateLocation(id, request, SecurityUtils.currentUser()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get rider profile and capacity usage (self or ADMIN)")
    public ResponseEntity<RiderProfileResponse> getProfile(@PathVariable UUID id) {
        return ResponseEntity.ok(riderService.getProfile(id, SecurityUtils.currentUser()));
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List dispatch offers for a rider (optional ?status=PENDING filter)")
    public ResponseEntity<List<RiderOfferResponse>> getOffers(
            @PathVariable UUID id,
            @RequestParam(value = "status", required = false) OfferStatus status
    ) {
        return ResponseEntity.ok(riderService.getOffers(id, status, SecurityUtils.currentUser()));
    }
}
