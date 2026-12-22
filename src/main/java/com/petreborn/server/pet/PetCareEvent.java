package com.petreborn.server.pet;

import java.util.UUID;

public record PetCareEvent(UUID ownerId, UUID petId, String action) {
}
