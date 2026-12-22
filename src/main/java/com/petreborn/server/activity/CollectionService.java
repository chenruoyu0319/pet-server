package com.petreborn.server.activity;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.pet.PetService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class CollectionService {
    private static final List<Collection> COLLECTIONS = List.of(
        new Collection("weekend_trip", "周末旅行", 4, List.of(new Piece("travel_postcard", "旅行明信片"),
            new Piece("travel_shell", "海边贝壳"), new Piece("travel_leaf", "山间枫叶"))),
        new Collection("cozy_corner", "温馨小角落", 6, List.of(new Piece("furniture_lamp", "复古台灯"),
            new Piece("furniture_cushion", "格纹坐垫"), new Piece("furniture_plant", "陶盆绿植"),
            new Piece("furniture_radio", "木壳收音机")))
    );
    private final Wallet wallet;
    private final PetService pets;

    CollectionService(Wallet wallet, PetService pets) {
        this.wallet = wallet;
        this.pets = pets;
    }

    @Transactional
    public View get(UUID ownerId) {
        return view(ownerId, wallet.lock(ownerId));
    }

    @Transactional
    public View claim(UUID ownerId, String code) {
        long balance = wallet.lock(ownerId);
        var view = view(ownerId, balance);
        var entry = view.entries().stream().filter(candidate -> candidate.code().equals(code)).findFirst()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "COLLECTION_NOT_FOUND", "找不到该套装"));
        if (entry.claimed()) return view;
        if (!entry.complete()) throw new ApiFailure(HttpStatus.CONFLICT, "COLLECTION_INCOMPLETE", "还没集齐这套收藏");
        wallet.change(ownerId, "collection_reward", code, entry.reward());
        return view(ownerId, balance + entry.reward());
    }

    private View view(UUID ownerId, long balance) {
        var inventory = pets.inventory(ownerId);
        var entries = COLLECTIONS.stream().map(collection -> {
            List<OwnedPiece> pieces = collection.pieces().stream().map(piece -> new OwnedPiece(piece.code(), piece.name(),
                inventory.stream().filter(item -> item.itemCode().equals(piece.code())).mapToInt(PetService.InventoryItem::quantity)
                    .findFirst().orElse(0))).toList();
            boolean complete = pieces.stream().allMatch(piece -> piece.quantity() > 0);
            return new Entry(collection.code(), collection.label(), collection.reward(), pieces, complete,
                wallet.hasEntry(ownerId, "collection_reward", collection.code()));
        }).toList();
        var travel = ActivityService.travelCatalog().stream().map(option -> new Discovery(option.itemCode(), option.itemName(),
            "travel", "前往" + option.label() + "并领取纪念品"));
        var furniture = COLLECTIONS.stream().filter(set -> set.code().equals("cozy_corner")).flatMap(set -> set.pieces().stream())
            .map(piece -> new Discovery(piece.code(), piece.name(), "furniture", "通过道具兑换获得"));
        var catalog = Stream.concat(travel, furniture).map(item -> new CatalogItem(item.code(), item.name(), item.category(), item.source(),
            inventory.stream().filter(owned -> owned.itemCode().equals(item.code())).mapToInt(PetService.InventoryItem::quantity)
                .findFirst().orElse(0))).toList();
        return new View(balance, entries, catalog);
    }

    private record Collection(String code, String label, long reward, List<Piece> pieces) {
    }

    private record Piece(String code, String name) {
    }

    private record Discovery(String code, String name, String category, String source) {}

    record CatalogItem(String itemCode, String displayName, String category, String source, int quantity) {}

    record OwnedPiece(String itemCode, String displayName, int quantity) {
    }

    record Entry(String code, String label, long reward, List<OwnedPiece> pieces, boolean complete, boolean claimed) {
    }

    record View(long balance, List<Entry> entries, List<CatalogItem> catalog) {
    }
}
