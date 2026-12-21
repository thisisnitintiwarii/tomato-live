package com.tomato.live.evaluation;

import com.tomato.live.auth.ApiErrors;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "tomato.evaluation.enabled", havingValue = "true")
public class EvaluationController {
    private final EvaluationService service;

    @Operation(tags = "Evaluation", summary = "Create evaluation actors near a location",
            description = "Public when EVAL_ENABLED=true. Each call creates new accounts. Counts may be zero. "
                    + "Riders require latitude within ±85.05112878 degrees. Tokens are raw JWTs.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = EvaluationActorsRequest.class),
                            examples = @ExampleObject(value = """
                                    {"riders":100,"restaurants":10,"customers":200,
                                     "near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}
                                    """))),
            responses = {
                @ApiResponse(responseCode = "200", description = "Created actors. Example shows one per role.",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = EvaluationActorsResponse.class),
                                examples = @ExampleObject(value = """
                                    {
                                      "riders":[{"id":"cb04087b-172a-4b17-91b3-83ea7840533c","token":"<rider-jwt>","capacity":2}],
                                      "restaurants":[{"id":"37c04589-eec9-4be1-b419-862b2a131bbe","token":"<restaurant-jwt>"}],
                                      "customers":[{"id":"243af886-9a20-4463-a9aa-0bc20038d865","token":"<customer-jwt>"}]
                                    }
                                    """))),
                @ApiResponse(responseCode = "400", description = "Invalid input, unsupported rider latitude or count above configured limit",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrors.ErrorBody.class),
                                examples = @ExampleObject(value = "{\"status\":400,\"message\":\"Invalid request\"}"))),
                @ApiResponse(responseCode = "503", description = "Rider location storage unavailable",
                        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrors.ErrorBody.class),
                                examples = @ExampleObject(value = "{\"status\":503,\"message\":\"Service Unavailable\"}")))
            })
    @PostMapping("/api/eval/actors")
    public EvaluationActorsResponse create(@Valid @RequestBody EvaluationActorsRequest request) {
        return service.create(request);
    }
}
