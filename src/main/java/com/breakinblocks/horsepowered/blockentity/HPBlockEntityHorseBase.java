package com.breakinblocks.horsepowered.blockentity;

import com.breakinblocks.horsepowered.config.HorsePowerConfig;
import com.breakinblocks.horsepowered.util.PreviewEntityIds;
import com.breakinblocks.horsepowered.util.WorkerStats;
import com.google.common.collect.Lists;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class HPBlockEntityHorseBase extends HPBlockEntityBase {

    private static final Logger LOGGER = LoggerFactory.getLogger(HPBlockEntityHorseBase.class);

    // 24 points around a 3-block-radius circle (PATH values are doubled in getPathPosition).
    protected static final int PATH_POINTS = 24;
    protected static final double CIRCLE_RADIUS = 1.5;
    protected static final double[][] PATH;

    static {
        PATH = new double[PATH_POINTS][2];
        for (int i = 0; i < PATH_POINTS; i++) {
            double angle = 2.0 * Math.PI * i / PATH_POINTS;
            PATH[i][0] = Math.sin(angle) * CIRCLE_RADIUS;
            PATH[i][1] = -Math.cos(angle) * CIRCLE_RADIUS;
        }
    }

    protected AABB[] searchAreas = new AABB[PATH_POINTS];
    protected List<BlockPos> searchPos = null;
    protected List<BlockPos> floorPos = null;
    protected int origin = -1;
    protected int target = -1;

    protected CompoundTag workerEntityData;
    protected String workerEntityTypeId;
    protected String workerDisplayName;
    protected boolean hasVirtualWorker = false;

    protected double virtualX, virtualZ;
    protected double prevVirtualX, prevVirtualZ;
    protected float virtualYRot, prevVirtualYRot;
    protected float workerEntityHeight = 1.4f;

    protected boolean valid = false;
    protected int validationTimer = 0;
    protected boolean running = false;
    protected boolean wasRunning = false;

    private transient Entity cachedRenderEntity;
    private transient String cachedRenderEntityType;

    protected int highlightTimer = 0;
    public static final int HIGHLIGHT_DURATION = 100;

    private static final double MOVEMENT_SPEED = 0.12;

    protected double pathSpeedMultiplier = 1.0;
    protected double jumpStrength = -1;
    protected double workerSpeedMultiplier = 1.0;

    public HPBlockEntityHorseBase(BlockEntityType<?> type, BlockPos pos, BlockState state, int inventorySize) {
        super(type, pos, state, inventorySize);
    }

    @Override
    public void preRemoveSideEffects(BlockPos pos, BlockState state) {
        if (hasVirtualWorker && level != null && !level.isClientSide()) {
            spawnStoredEntity();
            Containers.dropItemStack(level, pos.getX(), pos.getY() + 1, pos.getZ(), new ItemStack(Items.LEAD));
        }
        super.preRemoveSideEffects(pos, state);
    }

    public boolean validateArea() {
        if (level == null) return false;

        if (searchPos == null) {
            searchPos = Lists.newArrayList();
            floorPos = Lists.newArrayList();

            for (int x = -3; x <= 3; x++) {
                for (int z = -3; z <= 3; z++) {
                    if ((x <= 1 && x >= -1) && (z <= 1 && z >= -1)) {
                        continue;
                    }
                    searchPos.add(worldPosition.offset(x, 0, z));
                    searchPos.add(worldPosition.offset(x, 1, z));
                    floorPos.add(worldPosition.offset(x, -1, z));
                }
            }
        }

        int obstructions = 0;
        int tolerance = HorsePowerConfig.pathObstructionTolerance.get();
        for (BlockPos pos : searchPos) {
            if (!isClearSpace(pos)) {
                obstructions++;
                if (obstructions > tolerance) {
                    return false;
                }
            }
        }
        for (BlockPos pos : floorPos) {
            if (!isValidFloor(pos)) {
                return false;
            }
        }
        pathSpeedMultiplier = computePathSpeedMultiplier();
        return true;
    }

    private boolean isClearSpace(BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.canBeReplaced() || state.getCollisionShape(level, pos).isEmpty();
    }

    private boolean isValidFloor(BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isFaceSturdy(level, pos, Direction.UP)
                || HorsePowerConfig.hasPathSpeedEntry(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    private double computePathSpeedMultiplier() {
        if (level == null) return 1.0;
        Set<BlockPos> seen = new HashSet<>();
        double sum = 0;
        int count = 0;
        int floorY = worldPosition.getY() - 1;
        for (int i = 0; i < PATH_POINTS; i++) {
            double pathX = worldPosition.getX() + 0.5 + PATH[i][0] * 2;
            double pathZ = worldPosition.getZ() + 0.5 + PATH[i][1] * 2;
            BlockPos pos = new BlockPos((int) Math.floor(pathX), floorY, (int) Math.floor(pathZ));
            if (!seen.add(pos)) continue;
            Identifier id =
                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
            sum += HorsePowerConfig.getPathSpeedMultiplier(id);
            count++;
        }
        return count > 0 ? sum / count : 1.0;
    }

    public abstract boolean targetReached();

    public abstract int getPositionOffset();

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);

        target = input.getIntOr("target", -1);
        origin = input.getIntOr("origin", -1);
        valid = input.getBooleanOr("valid", false);
        running = input.getBooleanOr("running", true);
        pathSpeedMultiplier = input.getDoubleOr("pathSpeedMultiplier", 1.0);
        jumpStrength = input.getDoubleOr("jumpStrength", -1);
        workerSpeedMultiplier = input.getDoubleOr("workerSpeedMultiplier", 1.0);

        boolean hadWorkerBefore = hasVirtualWorker;
        String previousTypeId = workerEntityTypeId;
        hasVirtualWorker = input.getBooleanOr("hasVirtualWorker", false);
        if (hasVirtualWorker) {
            input.read("workerEntityData", CompoundTag.CODEC).ifPresent(tag -> workerEntityData = tag);
            workerEntityTypeId = input.getStringOr("workerEntityTypeId", null);
            workerDisplayName = input.getStringOr("workerDisplayName", "Worker");
            workerEntityHeight = input.getFloatOr("workerEntityHeight", 1.4f);

            double loadedX = input.getDoubleOr("virtualX", worldPosition.getX() + 0.5);
            double loadedZ = input.getDoubleOr("virtualZ", worldPosition.getZ() + 0.5);
            float loadedYRot = input.getFloatOr("virtualYRot", 0f);

            if (hadWorkerBefore && level != null && level.isClientSide()) {
                // Incremental client sync: keep the client's smoothly-interpolated
                // rotation to avoid single-tick mirror flips.
                virtualX = loadedX;
                virtualZ = loadedZ;
                prevVirtualX = loadedX;
                prevVirtualZ = loadedZ;
            } else {
                virtualX = loadedX;
                virtualZ = loadedZ;
                virtualYRot = loadedYRot;
                prevVirtualX = loadedX;
                prevVirtualZ = loadedZ;
                prevVirtualYRot = loadedYRot;
            }

            // Preserve the cached entity across syncs so its walkAnimation isn't reset
            // by every setChanged() — that caused the rendered horse to twitch and never
            // play its full walk cycle.
            if (workerEntityTypeId == null || !workerEntityTypeId.equals(previousTypeId)) {
                cachedRenderEntity = null;
                cachedRenderEntityType = null;
            }
        } else {
            workerEntityData = null;
            workerEntityTypeId = null;
            workerDisplayName = null;
            cachedRenderEntity = null;
            cachedRenderEntityType = null;
        }
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);

        output.putInt("target", target);
        output.putInt("origin", origin);
        output.putBoolean("valid", valid);
        output.putBoolean("running", running);
        output.putDouble("pathSpeedMultiplier", pathSpeedMultiplier);
        output.putDouble("workerSpeedMultiplier", workerSpeedMultiplier);
        if (jumpStrength >= 0) {
            output.putDouble("jumpStrength", jumpStrength);
        }

        output.putBoolean("hasVirtualWorker", hasVirtualWorker);
        if (hasVirtualWorker) {
            if (workerEntityData != null) {
                output.store("workerEntityData", CompoundTag.CODEC, workerEntityData);
            }
            if (workerEntityTypeId != null) {
                output.putString("workerEntityTypeId", workerEntityTypeId);
            }
            if (workerDisplayName != null) {
                output.putString("workerDisplayName", workerDisplayName);
            }
            output.putFloat("workerEntityHeight", workerEntityHeight);

            output.putDouble("virtualX", virtualX);
            output.putDouble("virtualZ", virtualZ);
            output.putFloat("virtualYRot", virtualYRot);
        }
    }

    public void setWorker(PathfinderMob newWorker) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        newWorker.saveAsPassenger(output);
        workerEntityData = output.buildResult();
        workerEntityTypeId =
                BuiltInRegistries.ENTITY_TYPE.getKey(newWorker.getType()).toString();
        workerEntityHeight = newWorker.getBbHeight();
        hasVirtualWorker = true;
        jumpStrength = WorkerStats.resolveJumpStrength(newWorker);
        workerSpeedMultiplier = WorkerStats.speedMultiplier(jumpStrength);

        String name = newWorker.getDisplayName().getString();
        workerDisplayName = (name != null && !name.isEmpty())
                ? name
                : BuiltInRegistries.ENTITY_TYPE.getKey(newWorker.getType()).getPath();

        virtualX = newWorker.getX();
        virtualZ = newWorker.getZ();
        prevVirtualX = virtualX;
        prevVirtualZ = virtualZ;
        virtualYRot = newWorker.getYRot();
        prevVirtualYRot = virtualYRot;

        target = getClosestTarget();

        // Wait for the tick loop to confirm there's actually work before running.
        running = false;
        wasRunning = false;

        newWorker.discard();

        LOGGER.info(
                "[HorsePowered] setWorker at {}: Stored {} ({})", worldPosition, workerDisplayName, workerEntityTypeId);
        setChanged();
    }

    public void setWorkerToPlayer(Player player) {
        if (!hasVirtualWorker || level == null || level.isClientSide()) return;

        String name = workerDisplayName;
        PathfinderMob mob = releaseStoredEntity();
        if (mob == null) return;
        mob.setLeashedTo(player, true);
        LOGGER.info("[HorsePowered] setWorkerToPlayer at {}: Released {} to player", worldPosition, name);
        setChanged();
    }

    private void spawnStoredEntity() {
        if (!hasVirtualWorker || level == null || level.isClientSide()) return;

        String name = workerDisplayName;
        if (releaseStoredEntity() != null) {
            LOGGER.info("[HorsePowered] spawnStoredEntity at {}: Spawned {} back into world", worldPosition, name);
        }
    }

    private PathfinderMob releaseStoredEntity() {
        PathfinderMob mob = recreateEntity();
        if (mob == null) {
            LOGGER.warn(
                    "[HorsePowered] Could not recreate {} ({}) at {}, so it stays stored in the machine",
                    workerDisplayName,
                    workerEntityTypeId,
                    worldPosition);
            return null;
        }
        mob.setPos(virtualX, worldPosition.getY() + getPositionOffset(), virtualZ);
        if (!level.addFreshEntity(mob)) {
            UUID previous = mob.getUUID();
            mob.setUUID(UUID.randomUUID());
            if (!level.addFreshEntity(mob)) {
                LOGGER.warn(
                        "[HorsePowered] The world refused {} ({}) at {}, so it stays stored in the machine",
                        workerDisplayName,
                        workerEntityTypeId,
                        worldPosition);
                return null;
            }
            LOGGER.warn(
                    "[HorsePowered] {} at {} had UUID {}, which another entity already uses, so it was released as {}",
                    workerDisplayName,
                    worldPosition,
                    previous,
                    mob.getUUID());
        }
        clearVirtualWorker();
        return mob;
    }

    private PathfinderMob recreateEntity() {
        if (workerEntityData == null || workerEntityTypeId == null || level == null) return null;

        try {
            Identifier typeId = Identifier.parse(workerEntityTypeId);
            EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(typeId);
            Entity entity = type.create(level, EntitySpawnReason.LOAD);
            if (entity instanceof PathfinderMob mob) {
                ValueInput input =
                        TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), workerEntityData);
                mob.load(input);
                return mob;
            } else {
                LOGGER.warn(
                        "[HorsePowered] recreateEntity: Created entity is not a PathfinderMob: {}", workerEntityTypeId);
                if (entity != null) entity.discard();
            }
        } catch (Exception e) {
            LOGGER.error("[HorsePowered] recreateEntity: Failed to recreate entity of type {}", workerEntityTypeId, e);
        }
        return null;
    }

    private void clearVirtualWorker() {
        workerEntityData = null;
        workerEntityTypeId = null;
        workerDisplayName = null;
        hasVirtualWorker = false;
        jumpStrength = -1;
        workerSpeedMultiplier = 1.0;
        target = -1;
        origin = -1;
        running = false;
        cachedRenderEntity = null;
        cachedRenderEntityType = null;
    }

    public boolean hasWorker() {
        return hasVirtualWorker;
    }

    public boolean hasWorkerForDisplay() {
        return hasVirtualWorker;
    }

    public String getWorkerDisplayName() {
        return workerDisplayName;
    }

    public boolean isValid() {
        return valid;
    }

    public double getJumpStrength() {
        return jumpStrength >= 0 ? jumpStrength : WorkerStats.defaultJumpStrength();
    }

    public double getWorkerSpeedMultiplier() {
        return workerSpeedMultiplier;
    }

    public double getPathSpeedMultiplier() {
        return pathSpeedMultiplier;
    }

    private boolean updateWorkerStats() {
        if (!hasVirtualWorker) return false;
        boolean changed = false;
        if (jumpStrength < 0) {
            PathfinderMob mob = recreateEntity();
            jumpStrength = mob != null ? WorkerStats.resolveJumpStrength(mob) : WorkerStats.defaultJumpStrength();
            if (mob != null) mob.discard();
            changed = true;
        }
        double multiplier = WorkerStats.speedMultiplier(jumpStrength);
        if (Math.abs(multiplier - workerSpeedMultiplier) > 1.0e-6) {
            workerSpeedMultiplier = multiplier;
            changed = true;
        }
        return changed;
    }

    public double getVirtualX() {
        return virtualX;
    }

    public double getVirtualZ() {
        return virtualZ;
    }

    public float getVirtualYRot() {
        return virtualYRot;
    }

    public double getPrevVirtualX() {
        return prevVirtualX;
    }

    public double getPrevVirtualZ() {
        return prevVirtualZ;
    }

    public float getPrevVirtualYRot() {
        return prevVirtualYRot;
    }

    public double getVirtualY() {
        return worldPosition.getY() + getPositionOffset();
    }

    public float getWorkerEntityHeight() {
        return workerEntityHeight;
    }

    public String getWorkerEntityTypeId() {
        return workerEntityTypeId;
    }

    public CompoundTag getWorkerEntityData() {
        return workerEntityData;
    }

    public Entity getCachedRenderEntity() {
        if (level == null || !level.isClientSide() || !hasVirtualWorker) return null;

        if (cachedRenderEntity == null || !workerEntityTypeId.equals(cachedRenderEntityType)) {
            cachedRenderEntity = null;
            cachedRenderEntityType = null;

            if (workerEntityTypeId == null || workerEntityData == null) return null;

            try {
                Identifier typeId = Identifier.parse(workerEntityTypeId);
                EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(typeId);
                Entity entity = type.create(level, EntitySpawnReason.LOAD);
                if (entity != null) {
                    PreviewEntityIds.assign(entity);
                    ValueInput input =
                            TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), workerEntityData);
                    entity.load(input);
                    entity.setNoGravity(true);
                    entity.setSilent(true);
                    if (entity instanceof PathfinderMob mob) {
                        mob.setNoAi(true);
                    }
                    cachedRenderEntity = entity;
                    cachedRenderEntityType = workerEntityTypeId;
                }
            } catch (Exception e) {
                LOGGER.warn("[HorsePowered] Failed to create cached render entity: {}", workerEntityTypeId, e);
            }
        }

        return cachedRenderEntity;
    }

    public void showWorkingAreaHighlight() {
        highlightTimer = HIGHLIGHT_DURATION;
    }

    public boolean shouldShowHighlight() {
        return highlightTimer > 0;
    }

    public List<Map.Entry<BlockPos, Boolean>> getWorkingAreaPositions() {
        List<Map.Entry<BlockPos, Boolean>> positions = new ArrayList<>();
        if (level == null) return positions;

        if (searchPos == null) {
            validateArea();
        }

        if (searchPos != null) {
            for (BlockPos pos : searchPos) {
                positions.add(Map.entry(pos, isClearSpace(pos)));
            }
        }
        if (floorPos != null) {
            for (BlockPos pos : floorPos) {
                if (!isValidFloor(pos)) {
                    positions.add(Map.entry(pos, false));
                }
            }
        }
        return positions;
    }

    private Vec3 getPathPosition(int i) {
        double x = worldPosition.getX() + 0.5 + PATH[i][0] * 2;
        double y = worldPosition.getY() + getPositionOffset();
        double z = worldPosition.getZ() + 0.5 + PATH[i][1] * 2;
        return new Vec3(x, y, z);
    }

    protected int getClosestTarget() {
        if (!hasVirtualWorker) return 0;

        double dist = Double.MAX_VALUE;
        int closest = 0;

        for (int i = 0; i < PATH.length; i++) {
            Vec3 pos = getPathPosition(i);
            double dx = virtualX - pos.x;
            double dz = virtualZ - pos.z;
            double tmp = dx * dx + dz * dz;
            if (tmp < dist) {
                dist = tmp;
                closest = i;
            }
        }

        return closest;
    }

    public static <T extends HPBlockEntityHorseBase> void serverTick(
            Level level, BlockPos pos, BlockState state, T blockEntity) {
        blockEntity.tickServer();
    }

    public static <T extends HPBlockEntityHorseBase> void clientTick(
            Level level, BlockPos pos, BlockState state, T blockEntity) {
        blockEntity.tickClient();
    }

    protected void tickClient() {
        if (highlightTimer > 0) {
            highlightTimer--;
        }

        if (hasVirtualWorker) {
            if (running && valid) {
                moveVirtualPosition();
            } else {
                // Snap prev to current so the renderer doesn't oscillate between two
                // stale positions while interpolating across each tick boundary.
                prevVirtualX = virtualX;
                prevVirtualZ = virtualZ;
                prevVirtualYRot = virtualYRot;
            }
            updateCachedRenderEntity();
        }
    }

    // Rotation is set in VirtualWorkerRenderer right before extractRenderState
    // to avoid double-interpolation artifacts (single-tick 180° flips).
    private void updateCachedRenderEntity() {
        Entity entity = getCachedRenderEntity();
        if (entity == null) return;

        if (entity instanceof LivingEntity living) {
            if (running && valid) {
                living.walkAnimation.update(0.6f, 0.4f, 1.0f);
            } else {
                living.walkAnimation.update(0.0f, 0.4f, 1.0f);
            }
        }
    }

    protected void tickServer() {
        if (hasVirtualWorker && jumpStrength < 0 && updateWorkerStats()) {
            setChanged();
        }

        validationTimer--;
        if (validationTimer <= 0) {
            boolean wasValid = valid;
            double previousMultiplier = pathSpeedMultiplier;
            valid = validateArea();
            validationTimer = valid ? 220 : 60;
            boolean statsChanged = updateWorkerStats();
            if (wasValid != valid || Math.abs(previousMultiplier - pathSpeedMultiplier) > 1.0e-6 || statsChanged) {
                setChanged();
            }
        }

        boolean flag = false;

        if (valid && hasVirtualWorker) {
            if (!running && canWork()) {
                running = true;
            } else if (running && !canWork()) {
                running = false;
            }

            if (running != wasRunning) {
                target = getClosestTarget();
                wasRunning = running;
                setChanged();
            }

            if (running) {
                flag = moveVirtualPositionServer();
            }
        }

        if (flag) {
            setChanged();
        }
    }

    private boolean moveVirtualPositionServer() {
        if (target < 0 || target >= PATH.length) {
            target = 0;
        }

        boolean flag = false;

        Vec3 pathPos = getPathPosition(target);
        double y = worldPosition.getY() + getPositionOffset();

        searchAreas[target] =
                new AABB(pathPos.x - 0.5, y - 0.5, pathPos.z - 0.5, pathPos.x + 0.5, y + 1.5, pathPos.z + 0.5);

        double dx = virtualX - pathPos.x;
        double dz = virtualZ - pathPos.z;
        double distSq = dx * dx + dz * dz;

        if (distSq < 0.16) {
            int next = target + 1;
            int previous = target - 1;
            if (next >= PATH.length) next = 0;
            if (previous < 0) previous = PATH.length - 1;

            if (origin != target && target != previous) {
                origin = target;
                flag = targetReached();
            }
            target = next;
        }

        moveVirtualPosition();

        return flag;
    }

    private static final float ROTATION_SMOOTHING = 0.25f;

    private void moveVirtualPosition() {
        if (target < 0 || target >= PATH.length) return;

        prevVirtualX = virtualX;
        prevVirtualZ = virtualZ;
        prevVirtualYRot = virtualYRot;

        Vec3 pathPos = getPathPosition(target);

        double dx = pathPos.x - virtualX;
        double dz = pathPos.z - virtualZ;
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist > 0.1) {
            double speed = Math.min(dist, MOVEMENT_SPEED * pathSpeedMultiplier * workerSpeedMultiplier);
            double stepX = (dx / dist) * speed;
            double stepZ = (dz / dist) * speed;

            virtualX += stepX;
            virtualZ += stepZ;

            float targetYRot = (float) (Math.atan2(-dx, dz) * (180.0 / Math.PI));
            float diff = targetYRot - virtualYRot;
            while (diff < -180) diff += 360;
            while (diff > 180) diff -= 360;
            virtualYRot += diff * ROTATION_SMOOTHING;
        }
    }
}
