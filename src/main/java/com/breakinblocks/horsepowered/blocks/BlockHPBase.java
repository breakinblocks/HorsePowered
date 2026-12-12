package com.breakinblocks.horsepowered.blocks;

import com.breakinblocks.horsepowered.blockentity.HPBlockEntityBase;
import com.breakinblocks.horsepowered.blockentity.HPBlockEntityHorseBase;
import com.breakinblocks.horsepowered.util.Utils;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Prediction;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

public abstract class BlockHPBase extends Block implements EntityBlock {

    public BlockHPBase(Properties properties) {
        super(properties.noOcclusion());
    }

    public boolean isOcclusionShapeFullBlock(BlockState state, BlockGetter level, BlockPos pos) {
        return false;
    }

    public abstract void emptiedOutput(Level level, BlockPos pos);

    public int getSlot(BlockState state, float hitX, float hitY, float hitZ) {
        return -1;
    }

    public void onWorkerAttached(Player player, PathfinderMob creature) {}

    @Nullable
    protected abstract <T extends BlockEntity> BlockEntityTicker<T> createTicker(
            Level level, BlockState state, BlockEntityType<T> type);

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        return createTicker(level, state, type);
    }

    @SuppressWarnings("unchecked")
    @Nullable
    protected static <E extends BlockEntity, A extends BlockEntity> BlockEntityTicker<A> checkType(
            BlockEntityType<A> actual, BlockEntityType<E> expected, BlockEntityTicker<? super E> ticker) {
        return expected == actual ? (BlockEntityTicker<A>) ticker : null;
    }

    @Override
    protected void affectNeighborsAfterRemoval(
            BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
        // Container dropping and lead dropping is now handled in BlockEntity.preRemoveSideEffects
        // This method only needs to update neighbors
        Containers.updateNeighboursAfterDestroy(state, level, pos);
    }

    @Override
    protected InteractionResult useItemOn(
            ItemStack stack,
            BlockState state,
            Level level,
            BlockPos pos,
            Player player,
            InteractionHand hand,
            BlockHitResult hit) {
        BlockEntity blockEntity = level.getBlockEntity(pos);

        if (!(blockEntity instanceof HPBlockEntityBase te)) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }

        HPBlockEntityHorseBase horseTE = te instanceof HPBlockEntityHorseBase ? (HPBlockEntityHorseBase) te : null;

        // Check for leashed creatures nearby (for horse-powered blocks)
        if (horseTE != null && !horseTE.hasWorker()) {
            int x = pos.getX();
            int y = pos.getY();
            int z = pos.getZ();

            List<PathfinderMob> creatures = Utils.getValidCreatures(
                    level, new AABB(x - 7.0D, y - 7.0D, z - 7.0D, x + 7.0D, y + 7.0D, z + 7.0D));

            for (PathfinderMob mob : creatures) {
                if (mob.isLeashed() && mob.getLeashHolder() == player) {
                    if (!level.isClientSide()) {
                        mob.removeLeash();
                        horseTE.setWorker(mob);
                        onWorkerAttached(player, mob);
                    }
                    return InteractionResult.SUCCESS;
                }
            }
        }

        // Handle inserting items
        if (!stack.isEmpty() && te.isItemValidForSlot(0, stack)) {
            ItemStack inputSlot = te.getItem(0);

            if (inputSlot.isEmpty()) {
                if (level.isClientSide()) {
                    return InteractionResult.SUCCESS;
                }
                int inserted = Math.min(stack.getCount(), te.getMaxStackSize(stack));
                te.setItem(0, stack.copyWithCount(inserted));
                stack.shrink(inserted);
                return InteractionResult.SUCCESS;
            }

            if (HPBlockEntityBase.canCombine(inputSlot, stack)) {
                int maxTransfer = Math.min(te.getMaxStackSize(stack), stack.getMaxStackSize()) - inputSlot.getCount();
                int transferAmount = Math.min(stack.getCount(), maxTransfer);
                if (transferAmount > 0) {
                    if (level.isClientSide()) {
                        return InteractionResult.SUCCESS;
                    }
                    stack.shrink(transferAmount);
                    inputSlot.grow(transferAmount);
                    te.setChanged();
                    return InteractionResult.SUCCESS;
                }
            }

            int outputSlot = !te.getItem(1).isEmpty() ? 1 : (!te.getItem(2).isEmpty() ? 2 : -1);
            if (outputSlot < 0) {
                return InteractionResult.CONSUME;
            }
            if (level.isClientSide()) {
                return InteractionResult.SUCCESS;
            }
            ItemStack taken = te.removeItem(outputSlot, te.getItem(outputSlot).getCount());
            if (!taken.isEmpty()) {
                emptiedOutput(level, pos);
                player.getInventory().placeItemBackInInventory(taken, Prediction.SERVER_ONLY);
            }
            return InteractionResult.SUCCESS;
        }

        // Only try empty-hand interaction if the player's hand is actually empty
        // Otherwise, just consume the interaction to prevent accidental worker release
        if (stack.isEmpty()) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }
        return InteractionResult.PASS;
    }

    @Override
    protected InteractionResult useWithoutItem(
            BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        BlockEntity blockEntity = level.getBlockEntity(pos);

        if (!(blockEntity instanceof HPBlockEntityBase te)) {
            return InteractionResult.PASS;
        }

        HPBlockEntityHorseBase horseTE = te instanceof HPBlockEntityHorseBase ? (HPBlockEntityHorseBase) te : null;

        // Show working area highlight on shift+right-click with empty hand
        if (horseTE != null && player.isShiftKeyDown()) {
            if (level.isClientSide()) {
                horseTE.showWorkingAreaHighlight();
            }
            return InteractionResult.SUCCESS;
        }

        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }

        // Handle extracting items
        int slot = getSlot(
                state,
                (float) hit.getLocation().x - pos.getX(),
                (float) hit.getLocation().y - pos.getY(),
                (float) hit.getLocation().z - pos.getZ());

        ItemStack result = ItemStack.EMPTY;
        if (slot > -1) {
            result = te.removeItem(slot, te.getItem(slot).getCount());
        } else if (slot > -2) {
            // Try output slot first, then secondary, then input
            result = te.removeItem(1, te.getItem(1).getCount());
            if (result.isEmpty()) {
                result = te.removeItem(2, te.getItem(2).getCount());
                if (result.isEmpty()) {
                    result = te.removeItem(0, te.getItem(0).getCount());
                }
            }
            if (!result.isEmpty()) {
                emptiedOutput(level, pos);
            }
        }

        if (result.isEmpty()) {
            // Release worker if no other action
            if (horseTE != null) {
                horseTE.setWorkerToPlayer(player);
            }
        } else {
            player.getInventory().placeItemBackInInventory(result, Prediction.SERVER_ONLY);
        }

        te.setChanged();
        return InteractionResult.SUCCESS;
    }
}
