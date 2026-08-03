package ses.csoh.easiereasyplace.mining;

import ses.csoh.easiereasyplace.config.EepConfig;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Converts ordinary left-clicks into Litematica-aware actions. All placement and mining calls go
 * through the vanilla multiplayer interaction manager, so server-side reach, protection, item use
 * and tool durability rules remain authoritative.
 */
public final class EasyMiningController {
    private static final int FLUID_SETTLE_TIMEOUT_TICKS = 120;
    private static final int FLUID_SETTLE_MINIMUM_TICKS = 3;
    private static final int FLUID_FALL_SCAN_DEPTH = 32;
    /** Matches the printer convention: include a small block-boundary tolerance around the reach attribute. */
    private static final double INTERACTION_RANGE_TOLERANCE = 1.0D;

    private final EepConfig config;
    private BlockPos activeTarget;
    private Direction activeFace;
    private boolean activeFluidRecovery;
    private Block activeFluidRecoveryBlock;
    private BlockPos pendingFluidTarget;
    private Block pendingFluidBlock;
    private int fluidWaitTicks;
    private int originalHotbarSlot = -1;
    private int automaticallySelectedSlot = -1;
    private int cooldown;
    private List<String> cachedWhitelist = List.of();
    private int cachedWhitelistHash;
    private Set<String> protectedBlockIds = Set.of();

    public EasyMiningController(EepConfig config) {
        this.config = config;
    }

    public boolean tryStart(Minecraft minecraft) {
        refreshConfigCache();
        if (isHandlingAction()) {
            return true;
        }
        if (!canUseBase(minecraft) || cooldown > 0) {
            return false;
        }

        // Fluid mode intentionally replaces automatic mining for this click. If no eligible fluid
        // or usable filling block exists, returning false leaves the player's normal click intact.
        if (config.fluidFillEnabled) {
            return tryStartFluidFill(minecraft);
        }
        if (!config.easyMiningEnabled) {
            return false;
        }

        return findMiningTarget(minecraft)
                .map(target -> beginMining(minecraft, target.pos(), target.actualState(), false, null))
                .orElse(false);
    }

    public void tick(Minecraft minecraft) {
        refreshConfigCache();
        if (cooldown > 0) {
            cooldown--;
        }

        if (pendingFluidTarget != null) {
            tickPendingFluidFill(minecraft);
            return;
        }
        if (activeTarget == null) {
            return;
        }
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            finish(minecraft);
            return;
        }

        boolean actionEnabled = activeFluidRecovery ? config.fluidFillEnabled : config.easyMiningEnabled;
        if (!actionEnabled || !isActiveTargetStillValid(minecraft)) {
            stop(minecraft);
            return;
        }
        if (config.requireAttackHeld && !minecraft.options.keyAttack.isDown()) {
            stop(minecraft);
            return;
        }

        if (minecraft.level.getBlockState(activeTarget).isAir()) {
            finish(minecraft);
            return;
        }

        minecraft.gameMode.continueDestroyBlock(activeTarget, activeFace);
    }

    /** True while this mod owns the attack key, including the brief wait for a falling fill block. */
    public boolean isMining() {
        return isHandlingAction();
    }

    private boolean tryStartFluidFill(Minecraft minecraft) {
        // Do this first: without a usable hotbar material there is no reason to scan the schematic.
        Optional<FillMaterial> material = findFillMaterial(minecraft.player);
        if (material.isEmpty()) {
            return false;
        }
        Optional<Candidate> candidate = findFluidTarget(minecraft);
        if (candidate.isEmpty()) {
            return false;
        }

        Optional<BlockHitResult> hit = findPlacementHit(minecraft.level, candidate.get().pos(), minecraft.player);
        if (hit.isEmpty()) {
            return false;
        }

        selectHotbarSlot(minecraft, material.get().slot());
        InteractionResult result = minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, hit.get());
        if (!result.consumesAction()) {
            finish(minecraft);
            return false;
        }

        minecraft.player.swing(InteractionHand.MAIN_HAND);
        pendingFluidTarget = candidate.get().pos();
        pendingFluidBlock = material.get().block();
        fluidWaitTicks = 0;
        return true;
    }

    private void tickPendingFluidFill(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null
                || !config.fluidFillEnabled) {
            finish(minecraft);
            return;
        }
        if (config.requireAttackHeld && !minecraft.options.keyAttack.isDown()) {
            finish(minecraft);
            return;
        }

        fluidWaitTicks++;
        if (fluidWaitTicks < FLUID_SETTLE_MINIMUM_TICKS) {
            return;
        }

        Optional<BlockPos> settledBlock = findSettledFluidFillBlock(minecraft);
        if (settledBlock.isEmpty()) {
            if (fluidWaitTicks >= FLUID_SETTLE_TIMEOUT_TICKS) {
                finish(minecraft);
            }
            return;
        }
        if (!isWithinActionRange(minecraft.player, settledBlock.get())) {
            // The block is real, but sending a destroy packet outside the advertised reach is undesirable.
            // Keep waiting so the player can approach it while still holding the use key.
            if (fluidWaitTicks >= FLUID_SETTLE_TIMEOUT_TICKS) {
                finish(minecraft);
            }
            return;
        }

        BlockPos target = settledBlock.get();
        BlockState actual = minecraft.level.getBlockState(target);
        pendingFluidTarget = null;
        pendingFluidBlock = null;
        fluidWaitTicks = 0;
        beginMining(minecraft, target, actual, true, actual.getBlock());
    }

    private boolean beginMining(Minecraft minecraft, BlockPos target, BlockState actual, boolean fluidRecovery,
                                Block recoveryBlock) {
        selectBestTool(minecraft, actual);
        activeTarget = target;
        activeFace = faceTowardsPlayer(minecraft.player, target);
        activeFluidRecovery = fluidRecovery;
        activeFluidRecoveryBlock = recoveryBlock;
        if (!minecraft.gameMode.startDestroyBlock(activeTarget, activeFace)) {
            finish(minecraft);
            return false;
        }

        cooldown = config.miningCooldownTicks;
        minecraft.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private boolean canUseBase(Minecraft minecraft) {
        return minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null
                && SchematicWorldHandler.getSchematicWorld() != null;
    }

    private Optional<Candidate> findMiningTarget(Minecraft minecraft) {
        return findCandidate(minecraft, false);
    }

    private Optional<Candidate> findFluidTarget(Minecraft minecraft) {
        return findCandidate(minecraft, true);
    }

    private Optional<Candidate> findCandidate(Minecraft minecraft, boolean fluidOnly) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        Player player = minecraft.player;
        BlockPos center = player.blockPosition();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        double searchRange = getEffectiveSearchRange(player);
        int radius = (int) Math.ceil(searchRange);
        double maxDistanceSquared = searchRange * searchRange;
        Vec3 look = player.getLookAngle();
        Vec3 eye = player.getEyePosition();
        double playerX = player.getX();
        double playerY = player.getY();
        double playerZ = player.getZ();
        Comparator<Candidate> ordering = targetOrdering();

        Candidate best = null;
        for (int x = -radius; x <= radius; x++) {
            for (int y = -radius; y <= radius; y++) {
                for (int z = -radius; z <= radius; z++) {
                    pos.set(center.getX() + x, center.getY() + y, center.getZ() + z);
                    double centerX = pos.getX() + 0.5D;
                    double centerY = pos.getY() + 0.5D;
                    double centerZ = pos.getZ() + 0.5D;
                    double playerDeltaX = centerX - playerX;
                    double playerDeltaY = centerY - playerY;
                    double playerDeltaZ = centerZ - playerZ;
                    double distanceSquared = playerDeltaX * playerDeltaX
                            + playerDeltaY * playerDeltaY + playerDeltaZ * playerDeltaZ;
                    if (distanceSquared > maxDistanceSquared) {
                        continue;
                    }
                    if (!isWithinActionRange(player, pos)) {
                        continue;
                    }

                    BlockState planned = schematicWorld.getBlockState(pos);
                    BlockState actual = realWorld.getBlockState(pos);
                    FluidState fluid = actual.getFluidState();
                    if (fluidOnly) {
                        if ((actual.getBlock() != Blocks.WATER && actual.getBlock() != Blocks.LAVA)
                                || fluid.isEmpty() || !canDrain(fluid) || !shouldClear(planned, actual)) {
                            continue;
                        }
                    } else {
                        if (!fluid.isEmpty() || actual.isAir() || !shouldClear(planned, actual) || isProtected(actual)) {
                            continue;
                        }
                    }

                    double eyeDeltaX = centerX - eye.x;
                    double eyeDeltaY = centerY - eye.y;
                    double eyeDeltaZ = centerZ - eye.z;
                    double eyeDistance = Math.sqrt(eyeDeltaX * eyeDeltaX + eyeDeltaY * eyeDeltaY + eyeDeltaZ * eyeDeltaZ);
                    double alignment = eyeDistance > 0.0D
                            ? (eyeDeltaX * look.x + eyeDeltaY * look.y + eyeDeltaZ * look.z) / eyeDistance
                            : 1.0D;
                    Candidate next = new Candidate(pos.immutable(), actual, distanceSquared, alignment);
                    if (best == null || ordering.compare(next, best) < 0) {
                        best = next;
                    }
                }
            }
        }

        return Optional.ofNullable(best);
    }

    private Comparator<Candidate> targetOrdering() {
        return switch (config.targetPriority) {
            case NEAREST -> Comparator.comparingDouble(Candidate::distanceSquared);
            case LOOK_DIRECTION -> Comparator.comparingDouble((Candidate candidate) -> -candidate.lookAlignment())
                    .thenComparingDouble(Candidate::distanceSquared);
        };
    }

    private boolean canDrain(FluidState state) {
        return (config.drainWater && state.is(FluidTags.WATER))
                || (config.drainLava && state.is(FluidTags.LAVA));
    }

    private boolean isProtected(BlockState state) {
        if (config.skipBlockEntities && state.hasBlockEntity()) {
            return true;
        }
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return protectedBlockIds.contains(id);
    }

    private boolean isActiveTargetStillValid(Minecraft minecraft) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null) {
            return false;
        }

        BlockState actual = minecraft.level.getBlockState(activeTarget);
        if (actual.isAir() || !isWithinActionRange(minecraft.player, activeTarget)) {
            return false;
        }
        if (activeFluidRecovery) {
            return activeFluidRecoveryBlock != null && actual.is(activeFluidRecoveryBlock);
        }
        return actual.getFluidState().isEmpty()
                && !isProtected(actual)
                && shouldClear(schematicWorld.getBlockState(activeTarget), actual);
    }

    private Optional<FillMaterial> findFillMaterial(Player player) {
        Inventory inventory = player.getInventory();
        for (String allowedId : config.fluidFillBlockIds) {
            for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (stack.isEmpty() || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(allowedId)) {
                    continue;
                }
                Block block = Block.byItem(stack.getItem());
                if (block != Blocks.AIR) {
                    return Optional.of(new FillMaterial(slot, block));
                }
            }
        }
        return Optional.empty();
    }

    private Optional<BlockHitResult> findPlacementHit(Level world, BlockPos target, Player player) {
        for (Direction offsetFromTarget : Direction.values()) {
            BlockPos support = target.relative(offsetFromTarget);
            BlockState supportState = world.getBlockState(support);
            Direction face = offsetFromTarget.getOpposite();
            if (supportState.isAir() || supportState.hasBlockEntity() || !supportState.getFluidState().isEmpty()
                    || !supportState.isFaceSturdy(world, support, face)) {
                continue;
            }
            Vec3 hitPosition = Vec3.atCenterOf(support).add(
                    face.getStepX() * 0.5D, face.getStepY() * 0.5D, face.getStepZ() * 0.5D);
            if (!isWithinActionRange(player, support)) {
                continue;
            }
            return Optional.of(new BlockHitResult(hitPosition, face, support, false));
        }
        return Optional.empty();
    }

    private Optional<BlockPos> findSettledFluidFillBlock(Minecraft minecraft) {
        if (pendingFluidTarget == null || pendingFluidBlock == null) {
            return Optional.empty();
        }
        if (!(pendingFluidBlock instanceof FallingBlock)) {
            BlockState state = minecraft.level.getBlockState(pendingFluidTarget);
            return state.is(pendingFluidBlock) ? Optional.of(pendingFluidTarget) : Optional.empty();
        }

        for (int depth = 0; depth <= FLUID_FALL_SCAN_DEPTH; depth++) {
            BlockPos pos = pendingFluidTarget.offset(0, -depth, 0);
            BlockState state = minecraft.level.getBlockState(pos);
            if (state.is(pendingFluidBlock)
                    && !FallingBlock.isFree(minecraft.level.getBlockState(pos.below()))) {
                return Optional.of(pos);
            }
        }
        return Optional.empty();
    }

    /**
     * A large work range is only a client-side search bound.  When the default safety option is
     * on, the current server-synchronised player attribute caps that search just like the printer
     * revisions the project is compatible with.
     */
    private double getEffectiveSearchRange(Player player) {
        if (!config.respectServerInteractionRange) {
            return config.interactionRange;
        }
        return Math.min(config.interactionRange, player.blockInteractionRange() + INTERACTION_RANGE_TOLERANCE);
    }

    private boolean isWithinActionRange(Player player, BlockPos pos) {
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > config.interactionRange * config.interactionRange) {
            return false;
        }
        return !config.respectServerInteractionRange || isWithinServerInteractionRange(player, pos);
    }

    /** Uses the block's nearest point rather than its center, matching vanilla's reach geometry. */
    private static boolean isWithinServerInteractionRange(Player player, BlockPos pos) {
        Vec3 eye = player.getEyePosition();
        double dx = Math.max(Math.max(pos.getX() - eye.x, eye.x - (pos.getX() + 1)), 0.0D);
        double dy = Math.max(Math.max(pos.getY() - eye.y, eye.y - (pos.getY() + 1)), 0.0D);
        double dz = Math.max(Math.max(pos.getZ() - eye.z, eye.z - (pos.getZ() + 1)), 0.0D);
        double range = player.blockInteractionRange() + INTERACTION_RANGE_TOLERANCE;
        return dx * dx + dy * dy + dz * dz < range * range;
    }

    private boolean shouldClear(BlockState planned, BlockState actual) {
        return planned.isAir() || (config.removeMismatchedBlocks && !planned.equals(actual));
    }

    private void selectBestTool(Minecraft minecraft, BlockState blockState) {
        if (!config.autoSelectTool || minecraft.player == null) {
            return;
        }

        Inventory inventory = minecraft.player.getInventory();
        int selected = inventory.getSelectedSlot();
        int bestSlot = selected;
        float bestSpeed = inventory.getItem(selected).getDestroySpeed(blockState);

        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            float speed = stack.getDestroySpeed(blockState);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = slot;
            }
        }
        selectHotbarSlot(minecraft, bestSlot);
    }

    private void selectHotbarSlot(Minecraft minecraft, int slot) {
        Inventory inventory = minecraft.player.getInventory();
        int selected = inventory.getSelectedSlot();
        if (selected == slot) {
            return;
        }
        if (originalHotbarSlot < 0) {
            originalHotbarSlot = selected;
        }
        automaticallySelectedSlot = slot;
        inventory.setSelectedSlot(slot);
        if (minecraft.getConnection() != null) {
            minecraft.getConnection().send(new ServerboundSetCarriedItemPacket(slot));
        }
    }

    private static Direction faceTowardsPlayer(Player player, BlockPos pos) {
        Vec3 difference = player.getEyePosition().subtract(Vec3.atCenterOf(pos));
        return Direction.getNearest(BlockPos.containing(difference), Direction.UP);
    }

    private boolean isHandlingAction() {
        return activeTarget != null || pendingFluidTarget != null;
    }

    private void refreshConfigCache() {
        List<String> current = config.protectedBlockIds == null ? List.of() : config.protectedBlockIds;
        int hash = current.hashCode();
        if (current != cachedWhitelist || hash != cachedWhitelistHash) {
            cachedWhitelist = current;
            cachedWhitelistHash = hash;
            protectedBlockIds = Set.copyOf(current);
        }
    }

    private void stop(Minecraft minecraft) {
        if (minecraft.gameMode != null) {
            minecraft.gameMode.stopDestroyBlock();
        }
        finish(minecraft);
    }

    private void finish(Minecraft minecraft) {
        if (originalHotbarSlot >= 0 && config.restoreSelectedSlot && minecraft.player != null
                && minecraft.getConnection() != null
                && minecraft.player.getInventory().getSelectedSlot() == automaticallySelectedSlot) {
            minecraft.player.getInventory().setSelectedSlot(originalHotbarSlot);
            minecraft.getConnection().send(new ServerboundSetCarriedItemPacket(originalHotbarSlot));
        }
        originalHotbarSlot = -1;
        automaticallySelectedSlot = -1;
        activeTarget = null;
        activeFace = null;
        activeFluidRecovery = false;
        activeFluidRecoveryBlock = null;
        pendingFluidTarget = null;
        pendingFluidBlock = null;
        fluidWaitTicks = 0;
    }

    private record Candidate(BlockPos pos, BlockState actualState, double distanceSquared, double lookAlignment) {
    }

    private record FillMaterial(int slot, Block block) {
    }
}
