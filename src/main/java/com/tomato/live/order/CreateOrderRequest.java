package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import com.tomato.live.validation.StrictInteger;
import tools.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record CreateOrderRequest(
        @JsonProperty("restaurant_id") @NotNull UUID restaurantId,
        @NotEmpty @Size(max = 100) List<@NotNull @Valid OrderItem> items,
        @JsonProperty("delivery_location") @NotNull @Valid Destination deliveryLocation) {

    public record OrderItem(@Schema(example = "Meal") @NotBlank @Size(max = 150) String name,
                            @Schema(example = "2") @NotNull @Positive @JsonDeserialize(using = StrictInteger.class) Integer quantity,
                            @JsonProperty("unit_price") @NotNull @Positive
                            @Schema(example = "225.00") @Digits(integer = 10, fraction = 2) BigDecimal unitPrice) {}

    public record Destination(
            @Schema(example = "12.9716") @NotNull @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 2, fraction = 6) BigDecimal lat,
            @Schema(example = "77.5946") @NotNull @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 6) BigDecimal lng) {}
}
