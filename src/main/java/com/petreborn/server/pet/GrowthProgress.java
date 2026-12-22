package com.petreborn.server.pet;

public record GrowthProgress(long level, String stage, int pointsIntoLevel, int pointsPerLevel) {
    private static final int POINTS_PER_LEVEL = 12;

    public static GrowthProgress from(long points) {
        long level = points / POINTS_PER_LEVEL + 1;
        String stage = level >= 4 ? "mature" : level >= 2 ? "growing" : "young";
        return new GrowthProgress(level, stage, (int) (points % POINTS_PER_LEVEL), POINTS_PER_LEVEL);
    }
}
