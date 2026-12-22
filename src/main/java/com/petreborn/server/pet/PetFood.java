package com.petreborn.server.pet;

enum PetFood {
    SNACK("food_basic", 20), STEW("food_stew", 35), PORRIDGE("food_porridge", 30);

    final String code;
    final int satiety;

    PetFood(String code, int satiety) {
        this.code = code;
        this.satiety = satiety;
    }

    static PetFood find(String code) {
        for (var food : values()) {
            if (food.code.equals(code)) return food;
        }
        return null;
    }
}
