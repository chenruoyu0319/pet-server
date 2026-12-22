package com.petreborn.server.pet;

import java.time.Instant;
import java.util.Objects;

public record PetState(int satiety, Mood mood, boolean dirty, long growth, Instant lastSettledAt,
                       int hungryTicks, int dirtyTicks) {
    public enum Mood {
        NORMAL,
        HAPPY
    }

    public PetState {
        if (satiety < 0 || satiety > 100 || growth < 0) {
            throw new IllegalArgumentException("Invalid pet state");
        }
        Objects.requireNonNull(mood, "mood");
        Objects.requireNonNull(lastSettledAt, "lastSettledAt");
    }

    public PetState(int satiety, Mood mood, boolean dirty, long growth, Instant lastSettledAt) {
        this(satiety, mood, dirty, growth, lastSettledAt, 0, 0);
    }

    public static PetState initial(Instant now) {
        return new PetState(60, Mood.NORMAL, false, 0, now);
    }
}
