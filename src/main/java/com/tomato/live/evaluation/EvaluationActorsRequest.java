package com.tomato.live.evaluation;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;

public record EvaluationActorsRequest(
        @NotNull @PositiveOrZero @JsonDeserialize(using = StrictInteger.class) Integer riders,
        @NotNull @PositiveOrZero @JsonDeserialize(using = StrictInteger.class) Integer restaurants,
        @NotNull @PositiveOrZero @JsonDeserialize(using = StrictInteger.class) Integer customers,
        @NotNull @Valid Near near,
        @JsonProperty("rider_capacity") @NotNull @Positive
        @JsonDeserialize(using = StrictInteger.class) Integer riderCapacity) {

    public record Near(
            @NotNull @DecimalMin("-90") @DecimalMax("90")
            @JsonDeserialize(using = Coordinate.class) BigDecimal lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180")
            @JsonDeserialize(using = Coordinate.class) BigDecimal lng) {}

    static class Coordinate extends ValueDeserializer<BigDecimal> {
        @Override
        public BigDecimal deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.currentToken().isNumeric()) {
                return context.reportInputMismatch(BigDecimal.class, "Expected a coordinate");
            }
            return parser.getDecimalValue();
        }
    }

    // Jackson otherwise accepts numeric strings and truncates fractional counts.
    static class StrictInteger extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "Expected an integer");
            }
            return parser.getIntValue();
        }
    }
}
