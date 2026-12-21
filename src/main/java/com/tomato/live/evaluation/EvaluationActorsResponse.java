package com.tomato.live.evaluation;

import java.util.List;
import java.util.UUID;

public record EvaluationActorsResponse(List<RiderActor> riders, List<Actor> restaurants, List<Actor> customers) {
    public record Actor(UUID id, String token) {}
    public record RiderActor(UUID id, String token, int capacity) {}
}
