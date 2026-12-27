package com.tomato.live.eval;

import com.tomato.live.eval.EvalDtos.EvalActorsRequest;
import com.tomato.live.eval.EvalDtos.EvalActorsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Only mounted when {@code EVAL_ENABLED=true} ({@code tomato.eval.enabled=true}).
 * In production environments where the flag is false, this endpoint does not exist (404).
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "tomato.eval.enabled", havingValue = "true")
@Tag(name = "Evaluation", description = "Flag-gated test actor seeding endpoint")
public class EvalController {

    private final EvalActorsService evalActorsService;

    public EvalController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    @Operation(summary = "Provision riders, restaurants, and customers near given coordinates with JWTs")
    public ResponseEntity<EvalActorsResponse> createActors(@Valid @RequestBody EvalActorsRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(evalActorsService.createActors(request));
    }
}
