package com.petreborn.server.pet;

import java.time.Duration;
import java.time.Instant;

public final class PetCareRules {
    private static final long TICK_MILLIS = Duration.ofMinutes(30).toMillis();
    private static final long MAX_CATCHUP_TICKS = Duration.ofHours(8).toMillis() / TICK_MILLIS;
    private static final int HUNGRY_THRESHOLD = 35;
    private static final int HUNGER_CARE_TICKS = 4;
    private static final int DIRT_CARE_TICKS = 8;

    private PetCareRules() {
    }

    public static PetState settle(PetState state, Instant now) {
        long elapsedMillis = Duration.between(state.lastSettledAt(), now).toMillis();
        long elapsedTicks = elapsedMillis / TICK_MILLIS;
        if (elapsedTicks < 1) {
            return state;
        }

        long ticks = Math.min(MAX_CATCHUP_TICKS, elapsedTicks);
        int satiety = state.satiety();
        long growth = state.growth();
        int hungryTicks = state.hungryTicks();
        int dirtyTicks = state.dirtyTicks();
        for (long tick = 0; tick < ticks; tick++) {
            satiety = Math.max(0, satiety - 2);
            hungryTicks = satiety <= HUNGRY_THRESHOLD ? Math.min(HUNGER_CARE_TICKS, hungryTicks + 1) : 0;
            dirtyTicks = state.dirty() ? Math.min(DIRT_CARE_TICKS, dirtyTicks + 1) : 0;
            if (!state.dirty() && satiety > HUNGRY_THRESHOLD && growth < Long.MAX_VALUE) {
                growth++;
            }
        }

        Instant lastSettledAt = state.lastSettledAt().plusMillis(elapsedTicks * TICK_MILLIS);
        return new PetState(satiety, state.mood(), state.dirty(), growth, lastSettledAt, hungryTicks, dirtyTicks);
    }

    public static boolean isHungry(PetState state) {
        return state.satiety() <= HUNGRY_THRESHOLD;
    }

    public static PetState feed(PetState state) {
        return feed(state, PetFood.SNACK);
    }

    static PetState feed(PetState state, PetFood food) {
        int satiety = Math.min(100, state.satiety() + food.satiety);
        return new PetState(satiety, state.mood(), state.dirty(), state.growth(), state.lastSettledAt(),
            satiety <= HUNGRY_THRESHOLD ? state.hungryTicks() : 0, state.dirtyTicks());
    }

    public static PetState clean(PetState state) {
        return new PetState(state.satiety(), state.mood(), false, state.growth(), state.lastSettledAt(),
            state.hungryTicks(), 0);
    }

    public static PetState play(PetState state) {
        return new PetState(state.satiety(), PetState.Mood.HAPPY, true, state.growth(), state.lastSettledAt(),
            state.hungryTicks(), state.dirtyTicks());
    }
}
