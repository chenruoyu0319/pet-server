package com.petreborn.server.pet;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PetCareRulesTest {
    private final Instant start = Instant.parse("2026-12-02T00:00:00Z");
    private final PetState initial = PetState.initial(start);

    @Test
    void derivesGrowthProgressAcrossLevelAndStageBoundaries() {
        assertEquals(new GrowthProgress(1, "young", 0, 12), GrowthProgress.from(0));
        assertEquals(new GrowthProgress(1, "young", 11, 12), GrowthProgress.from(11));
        assertEquals(new GrowthProgress(2, "growing", 0, 12), GrowthProgress.from(12));
        assertEquals(new GrowthProgress(3, "growing", 11, 12), GrowthProgress.from(35));
        assertEquals(new GrowthProgress(4, "mature", 0, 12), GrowthProgress.from(36));
    }

    @Test
    void settlesCompleteTicksAndKeepsTheRemainder() {
        Instant checkpoint = start.plus(Duration.ofMinutes(30));
        Instant now = checkpoint.plusSeconds(30);

        assertSame(initial, PetCareRules.settle(initial, checkpoint.minusMillis(1)));
        assertSame(initial, PetCareRules.settle(initial, start.minusSeconds(1)));

        PetState settled = PetCareRules.settle(initial, now);
        assertEquals(58, settled.satiety());
        assertEquals(1, settled.growth());
        assertEquals(checkpoint, settled.lastSettledAt());
        assertSame(settled, PetCareRules.settle(settled, now));
    }

    @Test
    void capsOfflineCatchupAndDoesNotReplaySkippedTime() {
        Instant now = start.plus(Duration.ofHours(9));

        PetState settled = PetCareRules.settle(initial, now);
        assertEquals(28, settled.satiety());
        assertEquals(12, settled.growth());
        assertEquals(now, settled.lastSettledAt());
        assertTrue(PetCareRules.isHungry(settled));
        assertSame(settled, PetCareRules.settle(settled, now));

        PetState fed = PetCareRules.feed(settled);
        assertEquals(48, fed.satiety());
        assertFalse(PetCareRules.isHungry(fed));
        assertEquals(12, fed.growth());
    }

    @Test
    void keepsWeekOfOfflineAndRoutineGrowthWithinExistingStages() {
        Instant returning = start.plus(Duration.ofDays(7));
        var freshReturn = PetCareRules.settle(initial, returning);
        assertEquals(12, freshReturn.growth());
        assertEquals(2, GrowthProgress.from(freshReturn.growth()).level());
        var older = new PetState(60, PetState.Mood.HAPPY, false, 120, start);
        var olderReturn = PetCareRules.settle(older, returning);
        assertEquals(132, olderReturn.growth());
        assertEquals("mature", GrowthProgress.from(olderReturn.growth()).stage());
        assertSame(olderReturn, PetCareRules.settle(olderReturn, returning));

        PetState daily = initial;
        long[] expectedGrowth = {16, 32, 42, 46, 46, 46, 46};
        for (int day = 1; day <= 7; day++) {
            daily = PetCareRules.clean(PetCareRules.play(PetCareRules.feed(daily)));
            daily = PetCareRules.settle(daily, start.plus(Duration.ofDays(day)));
            assertEquals(expectedGrowth[day - 1], daily.growth());
        }
        assertEquals(4, GrowthProgress.from(daily.growth()).level());
    }

    @Test
    void appliesCareAndGrowthBoundaries() {
        PetState playing = PetCareRules.play(initial);
        assertTrue(playing.dirty());
        assertEquals(PetState.Mood.HAPPY, playing.mood());
        assertFalse(PetCareRules.clean(playing).dirty());

        PetState settled = PetCareRules.settle(playing, start.plusSeconds(1800));
        assertEquals(0, settled.growth());
        assertEquals(58, settled.satiety());

        PetState starving = new PetState(1, PetState.Mood.NORMAL, false, 0, start);
        assertEquals(0, PetCareRules.settle(starving, start.plusSeconds(1800)).satiety());
        assertEquals(100, PetCareRules.feed(PetCareRules.feed(initial)).satiety());
    }

    @Test
    void tracksLongHungerAndDirtAndRecoversEachConditionIndependently() {
        var dirty = new PetState(35, PetState.Mood.NORMAL, true, 8, start);
        var before = PetCareRules.settle(dirty, start.plus(Duration.ofMinutes(119)));
        assertEquals(3, before.hungryTicks());
        assertEquals(3, before.dirtyTicks());
        var hungry = PetCareRules.settle(before, start.plus(Duration.ofHours(2)));
        assertEquals(4, hungry.hungryTicks());
        assertEquals(4, hungry.dirtyTicks());
        assertEquals(0, PetCareRules.feed(hungry).hungryTicks());
        var both = PetCareRules.settle(hungry, start.plus(Duration.ofHours(4)));
        assertEquals(4, both.hungryTicks());
        assertEquals(8, both.dirtyTicks());
        var cleaned = PetCareRules.clean(both);
        assertEquals(0, cleaned.dirtyTicks());
        assertEquals(4, cleaned.hungryTicks());
        var stillHungry = PetCareRules.settle(both, start.plus(Duration.ofHours(16)));
        assertEquals(4, PetCareRules.feed(stillHungry).hungryTicks());
        var recovered = PetCareRules.feed(PetCareRules.feed(PetCareRules.clean(stillHungry)));
        assertEquals(0, recovered.hungryTicks());
        assertEquals(0, recovered.dirtyTicks());
        assertEquals(8, recovered.growth());
    }
}
