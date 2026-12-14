package com.breakinblocks.horsepowered.util;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.Entity;

public final class PreviewEntityIds {

    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private PreviewEntityIds() {}

    public static void assign(Entity entity) {
        entity.setId(NEXT_ID.decrementAndGet());
    }
}
