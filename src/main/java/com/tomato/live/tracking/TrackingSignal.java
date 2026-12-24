package com.tomato.live.tracking;

import java.util.UUID;

public record TrackingSignal(String key) {
    public static TrackingSignal order(UUID id) { return new TrackingSignal("order:" + id); }
    public static TrackingSignal rider(UUID id) { return new TrackingSignal("rider:" + id); }
}
