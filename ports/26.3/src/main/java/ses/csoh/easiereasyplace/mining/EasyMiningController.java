package ses.csoh.easiereasyplace.mining;

import ses.csoh.easiereasyplace.config.EepConfig;
import ses.csoh.easiereasyplace.util.PlacementQueryHelper;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.util.position.IntBoundingBox;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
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
    private static final int HINT_COOLDOWN_TICKS = 40;
    private static final int MAX_FLUID_ATTEMPTS_PER_TICK = 4;

    private final EepConfig config;
    private BlockPos activeTarget;
    private Direction activeFace;
    private boolean activeFluidRecovery;
    private Block activeFluidRecoveryBlock;
    /** Remembers whether the temporary filler replaced lava, after the lava state itself is gone. */
    private boolean activeFluidRecoveryWasLava;
    private BlockPos pendingFluidTarget;
    private Block pendingFluidBlock;
    private boolean pendingFluidBoundaryTarget;
    private boolean pendingFluidWasLava;
    private int fluidWaitTicks;
    private int originalHotbarSlot = -1;
    private int automaticallySelectedSlot = -1;
    private int cooldown;
    private int hintCooldown;
    /** Set by a normal easy-mining action; continues only while the player keeps attack held. */
    private boolean queuedMining;
    /** Holds one pass over projected fluids plus their immediate, non-projected fluid neighbours. */
    private boolean queuedFluidFill;
    /** A safety abort consumes the held attack until it is released, so it cannot fall through to vanilla. */
    private boolean fluidSafetyLocked;
    private final ArrayDeque<FluidQueueTarget> fluidBoundaryTargets = new ArrayDeque<>();
    private final Set<BlockPos> handledFluidTargets = new HashSet<>();
    private List<String> cachedWhitelist = List.of();
    private int cachedWhitelistHash;
    private Set<String> protectedBlockIds = Set.of();

    public EasyMiningController(EepConfig config) {
        this.config = config;
    }

    public void reset() {
        activeTarget = null;
        activeFace = null;
        activeFluidRecovery = false;
        activeFluidRecoveryBlock = null;
        activeFluidRecoveryWasLava = false;
        pendingFluidTarget = null;
        pendingFluidBlock = null;
        pendingFluidBoundaryTarget = false;
        pendingFluidWasLava = false;
        fluidWaitTicks = 0;
        originalHotbarSlot = -1;
        automaticallySelectedSlot = -1;
        cooldown = 0;
        hintCooldown = 0;
        queuedMining = false;
        fluidSafetyLocked = false;
        endFluidQueue();
    }

    public boolean tryStart(Minecraft minecraft) {
        refreshConfigCache();
        if (minecraft.gui.screen() != null || minecraft.hitResult instanceof EntityHitResult) {
            if (isHandlingAction()) {
                stop(minecraft);
            }
            return false;
        }
        if (isHandlingAction()) {
            return true;
        }
        if (fluidSafetyLocked) {
            if (!minecraft.options.keyAttack.isDown()) {
                fluidSafetyLocked = false;
            } else {
                return config.fluidFillEnabled;
            }
        }
        // Easy mining is deliberately usable while looking away from the schematic, but never
        // steals a left-click that vanilla has identified as an entity attack or a GUI click.
        if (!canUseBase(minecraft)) {
            return false;
        }
        if (cooldown > 0) {
            // Do not leak a repeat click through to vanilla during the short queue cooldown.
            return config.easyMiningEnabled || config.fluidFillEnabled;
        }

        // Fluid mode intentionally replaces automatic mining for this click. If no eligible fluid
        // or usable filling block exists, returning false leaves the player's normal click intact.
        if (config.fluidFillEnabled) {
            beginFluidQueue();
            boolean started = tryStartFluidFill(minecraft);
            if (!started) {
                finish(minecraft);
                endFluidQueue();
            }
            return started || fluidSafetyLocked;
        }
        if (!config.easyMiningEnabled) {
            return false;
        }

        return tryStartMining(minecraft);
    }

    public void tick(Minecraft minecraft) {
        refreshConfigCache();
        if (fluidSafetyLocked && !minecraft.options.keyAttack.isDown()) {
            fluidSafetyLocked = false;
        }
        if (cooldown > 0) {
            cooldown--;
        }
        if (hintCooldown > 0) {
            hintCooldown--;
        }

        if (pendingFluidTarget != null) {
            tickPendingFluidFill(minecraft);
            return;
        }
        if (activeTarget == null) {
            // Starting a new queued target belongs to Minecraft.continueAttack(), where vanilla
            // normally advances block breaking. Only discard the queue here after a release.
            if (queuedMining && !minecraft.options.keyAttack.isDown()) {
                finish(minecraft);
            } else if (queuedFluidFill && !minecraft.options.keyAttack.isDown()) {
                finish(minecraft);
                endFluidQueue();
            }
            return;
        }
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
            finish(minecraft);
            endFluidQueue();
            return;
        }
        if (minecraft.gui.screen() != null) {
            // Closing an inventory must not leave the vanilla destroy manager holding a stale block.
            stop(minecraft);
            return;
        }

        BlockState actual = minecraft.level.getBlockState(activeTarget);
        if (isActiveTargetCompleted(actual)) {
            // Keep the hotbar session alive during continuous held-attack mining or fluid passes.
            boolean keepSession = (queuedMining && !activeFluidRecovery)
                    || (activeFluidRecovery && queuedFluidFill && minecraft.options.keyAttack.isDown());
            finish(minecraft, keepSession);
            return;
        }

        if (activeFluidRecovery) {
            FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, activeTarget,
                    activeFluidRecoveryWasLava);
            if (safetyFailure != FluidSafetyFailure.NONE) {
                abortFluidForSafety(minecraft, safetyFailure);
                return;
            }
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
    }

    /** True while this mod owns the attack key, including a queued fluid-fill pass. */
    public boolean isMining() {
        return isHandlingAction() || queuedFluidFill;
    }

    /**
     * Runs from Minecraft.continueAttack(), the same per-tick path vanilla uses to advance block
     * breaking. Keeping progression here prevents an automatic target from being restarted by
     * the regular input loop and lets a held attack key re-arm when the player walks to a new area.
     */
    public boolean handleAttackTick(Minecraft minecraft, boolean attackKeyDown) {
        refreshConfigCache();
        if (minecraft.gui.screen() != null || minecraft.hitResult instanceof EntityHitResult) {
            if (isHandlingAction()) {
                stop(minecraft);
            } else if (queuedMining) {
                finish(minecraft);
            } else if (queuedFluidFill) {
                finish(minecraft);
                endFluidQueue();
            }
            return false;
        }
        if (fluidSafetyLocked) {
            if (!attackKeyDown) {
                fluidSafetyLocked = false;
                return false;
            }
            return config.fluidFillEnabled;
        }

        if (pendingFluidTarget != null) {
            return true;
        }

        if (activeTarget != null) {
            if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
                finish(minecraft);
                endFluidQueue();
                return true;
            }
            BlockState actual = minecraft.level.getBlockState(activeTarget);
            if (isActiveTargetCompleted(actual)) {
                // tick() will observe the completed block and select the next queued target.
                return true;
            }
            if (activeFluidRecovery) {
                FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, activeTarget,
                        activeFluidRecoveryWasLava);
                if (safetyFailure != FluidSafetyFailure.NONE) {
                    abortFluidForSafety(minecraft, safetyFailure);
                    return true;
                }
            }
            boolean actionEnabled = activeFluidRecovery ? config.fluidFillEnabled : config.easyMiningEnabled;
            if (!actionEnabled || !isActiveTargetStillValid(minecraft)
                    || (config.requireAttackHeld && !attackKeyDown)) {
                stop(minecraft);
                // Do not leak this same held attack to the crosshair block after an automatic
                // target becomes invalid.
                return true;
            }

            minecraft.gameMode.continueDestroyBlock(activeTarget, activeFace);
            return true;
        }

        if (queuedFluidFill) {
            if (!attackKeyDown || !config.fluidFillEnabled || !canUseBase(minecraft)) {
                finish(minecraft);
                endFluidQueue();
                return false;
            }
            FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, null, false);
            if (safetyFailure != FluidSafetyFailure.NONE) {
                abortFluidForSafety(minecraft, safetyFailure);
                return true;
            }
            if (cooldown > 0) {
                return true;
            }

            boolean started = tryStartFluidFill(minecraft);
            if (!started) {
                finish(minecraft);
                endFluidQueue();
            }
            return started || fluidSafetyLocked;
        }

        if (queuedMining) {
            if (!attackKeyDown || !config.easyMiningEnabled || config.fluidFillEnabled || !canUseBase(minecraft)) {
                finish(minecraft);
                return false;
            }
            if (cooldown > 0) {
                return true;
            }

            boolean started = tryStartMining(minecraft);
            if (!started) {
                // The run has reached the end of the current reachable placement. Restore the
                // original hotbar slot only now, not after each instantly-broken block.
                finish(minecraft);
            }
            return started;
        }

        // startAttack() only fires for the initial click. If the player keeps holding the key
        // after finishing one selection and walks to another, continueAttack() re-arms mining.
        if (!attackKeyDown || !config.easyMiningEnabled || config.fluidFillEnabled || !canUseBase(minecraft)) {
            return false;
        }
        return tryStartMining(minecraft);
    }

    private boolean isActiveTargetCompleted(BlockState actual) {
        if (actual.isAir()) {
            return true;
        }
        // When draining water/lava, adjacent fluid can flow back into the cell on the exact tick
        // the temporary filler breaks. Treat that as a completed break so the fluid queue continues.
        return activeFluidRecovery && !actual.getFluidState().isEmpty()
                && (activeFluidRecoveryBlock == null || !actual.is(activeFluidRecoveryBlock));
    }

    private boolean tryStartFluidFill(Minecraft minecraft) {
        FluidSafetyFailure initialSafetyFailure = getFluidSafetyFailure(minecraft, null, false);
        if (initialSafetyFailure != FluidSafetyFailure.NONE) {
            abortFluidForSafety(minecraft, initialSafetyFailure);
            return false;
        }
        Optional<FillMaterial> material = findFillMaterial(minecraft.player);
        if (material.isEmpty()) {
            if (config.showStatusMessages && hintCooldown <= 0
                    && findNearestCandidate(minecraft, true, false).isPresent()) {
                minecraft.player.sendOverlayMessage(
                        Component.translatable("easiereasyplace.message.fluid.missingMaterial")
                                .withStyle(ChatFormatting.YELLOW));
                hintCooldown = HINT_COOLDOWN_TICKS;
            }
            return false;
        }

        int attempts = 0;
        while (attempts++ < MAX_FLUID_ATTEMPTS_PER_TICK) {
            Optional<FluidTargetSelection> selection = findFluidTarget(minecraft);
            if (selection.isEmpty()) {
                return false;
            }
            Candidate candidate = selection.get().candidate();
            boolean isLava = candidate.actualState().getFluidState().is(FluidTags.LAVA);
            FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, candidate.pos(), isLava);
            if (safetyFailure != FluidSafetyFailure.NONE) {
                abortFluidForSafety(minecraft, safetyFailure);
                return false;
            }

            Optional<BlockHitResult> hit = candidate.placementHit() != null
                    ? Optional.of(candidate.placementHit())
                    : findPlacementHit(minecraft.level, candidate.pos(), minecraft.player);
            if (hit.isEmpty()) {
                acceptFluidTarget(selection.get(), minecraft);
                continue;
            }

            selectHotbarSlot(minecraft, material.get().slot());
            InteractionResult result = minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, hit.get());
            if (!result.consumesAction()) {
                acceptFluidTarget(selection.get(), minecraft);
                continue;
            }

            minecraft.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            acceptFluidTarget(selection.get(), minecraft);
            pendingFluidTarget = candidate.pos();
            pendingFluidBlock = material.get().block();
            pendingFluidBoundaryTarget = selection.get().boundaryTarget();
            pendingFluidWasLava = isLava;
            fluidWaitTicks = 0;
            return true;
        }
        return false;
    }

    private void tickPendingFluidFill(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null
                || minecraft.gui.screen() != null || !config.fluidFillEnabled || pendingFluidTarget == null
                || (!pendingFluidBoundaryTarget && !PlacementQueryHelper.isInsideEnabledPlacement(pendingFluidTarget))) {
            finish(minecraft);
            endFluidQueue();
            return;
        }
        if (config.requireAttackHeld && !minecraft.options.keyAttack.isDown()) {
            finish(minecraft);
            endFluidQueue();
            return;
        }
        FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, pendingFluidTarget, pendingFluidWasLava);
        if (safetyFailure != FluidSafetyFailure.NONE) {
            abortFluidForSafety(minecraft, safetyFailure);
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
                endFluidQueue();
            }
            return;
        }
        // Check lava/footing safety on the actual settled block position as well (for falling sand/gravel).
        FluidSafetyFailure settledSafety = getFluidSafetyFailure(minecraft, settledBlock.get(), pendingFluidWasLava);
        if (settledSafety != FluidSafetyFailure.NONE) {
            abortFluidForSafety(minecraft, settledSafety);
            return;
        }
        if (!isWithinActionRange(minecraft.player, settledBlock.get())) {
            // The block is real, but sending a destroy packet outside the advertised reach is undesirable.
            // Keep waiting so the player can approach it while still holding the attack key.
            if (fluidWaitTicks >= FLUID_SETTLE_TIMEOUT_TICKS) {
                finish(minecraft);
                endFluidQueue();
            }
            return;
        }

        BlockPos target = settledBlock.get();
        BlockState actual = minecraft.level.getBlockState(target);
        boolean filledLava = pendingFluidWasLava;
        pendingFluidTarget = null;
        pendingFluidBlock = null;
        pendingFluidBoundaryTarget = false;
        pendingFluidWasLava = false;
        fluidWaitTicks = 0;
        beginMining(minecraft, target, actual, faceTowardsPlayer(minecraft.player, target), true, actual.getBlock(),
                filledLava);
    }

    private boolean beginMining(Minecraft minecraft, BlockPos target, BlockState actual, Direction face,
                                boolean fluidRecovery, Block recoveryBlock, boolean recoveryWasLava) {
        selectBestTool(minecraft, actual);
        // Fast tools (for example Efficiency V shovel on dirt) can finish in startDestroyBlock()
        // itself. A per-target delay would then dominate the run and make it look as if each
        // instant block needed several separate clicks.
        boolean instantBreak = actual.getDestroyProgress(minecraft.player, minecraft.level, target) >= 1.0F;
        activeTarget = target;
        activeFace = face;
        activeFluidRecovery = fluidRecovery;
        activeFluidRecoveryBlock = recoveryBlock;
        activeFluidRecoveryWasLava = recoveryWasLava;
        queuedMining = !fluidRecovery;
        if (!minecraft.gameMode.startDestroyBlock(activeTarget, activeFace)) {
            finish(minecraft);
            return false;
        }

        cooldown = instantBreak ? 0 : config.miningCooldownTicks;
        minecraft.player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        return true;
    }

    private boolean canUseBase(Minecraft minecraft) {
        return minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null
                && SchematicWorldHandler.getSchematicWorld() != null
                && PlacementQueryHelper.hasEnabledPlacement();
    }

    private Optional<Candidate> findMiningTarget(Minecraft minecraft) {
        return findCandidate(minecraft, false);
    }

    private boolean tryStartMining(Minecraft minecraft) {
        return findMiningTarget(minecraft)
                .map(target -> beginMining(minecraft, target.pos(), target.actualState(), target.face(), false, null,
                        false))
                .orElse(false);
    }

    private Optional<FluidTargetSelection> findFluidTarget(Minecraft minecraft) {
        // Boundary targets are processed before the next projected seed. They are deliberately
        // one block away from a seed only; this prevents a whole connected ocean from becoming an
        // unbounded flood-fill operation.
        int deferredCount = 0;
        int initialSize = fluidBoundaryTargets.size();
        while (!fluidBoundaryTargets.isEmpty() && deferredCount < initialSize) {
            FluidQueueTarget queuedTarget = fluidBoundaryTargets.peekFirst();
            Optional<Candidate> candidate = boundaryFluidCandidate(minecraft, queuedTarget.pos());
            if (candidate.isPresent()) {
                return Optional.of(new FluidTargetSelection(candidate.get(), !queuedTarget.projectionSeed(),
                        queuedTarget.projectionSeed(), true));
            }
            // If the cell is still drainable fluid inside reach but lacks a solid support face right
            // now, move it to the back of the queue so it can be retried once neighbours solidify.
            FluidQueueTarget popped = fluidBoundaryTargets.removeFirst();
            BlockState state = minecraft.level.getBlockState(popped.pos());
            if (isDrainableFluid(state, state.getFluidState()) && isWithinActionRange(minecraft.player, popped.pos())) {
                fluidBoundaryTargets.addLast(popped);
                deferredCount++;
            }
        }

        return findNearestCandidate(minecraft, true, true)
                .map(candidate -> new FluidTargetSelection(candidate, false, true, false));
    }

    private Optional<Candidate> boundaryFluidCandidate(Minecraft minecraft, BlockPos pos) {
        Player player = minecraft.player;
        BlockState actual = minecraft.level.getBlockState(pos);
        FluidState fluid = actual.getFluidState();
        if (!isDrainableFluid(actual, fluid) || !isWithinActionRange(player, pos)) {
            return Optional.empty();
        }
        Optional<BlockHitResult> hit = findPlacementHit(minecraft.level, pos, player);
        if (hit.isEmpty()) {
            return Optional.empty();
        }
        Vec3 eye = player.getEyePosition();
        double deltaX = pos.getX() + 0.5D - eye.x;
        double deltaY = pos.getY() + 0.5D - eye.y;
        double deltaZ = pos.getZ() + 0.5D - eye.z;
        return Optional.of(new Candidate(pos.immutable(), actual, faceTowardsPlayer(player, pos),
                deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ, hit.get()));
    }

    private void acceptFluidTarget(FluidTargetSelection selection, Minecraft minecraft) {
        BlockPos pos = selection.candidate().pos();
        handledFluidTargets.add(pos);
        if (selection.queuedTarget() && !fluidBoundaryTargets.isEmpty()) {
            fluidBoundaryTargets.removeFirst();
        }
        if (!selection.expandsNeighbours()) {
            return;
        }

        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        for (Direction direction : Direction.values()) {
            BlockPos neighbour = pos.relative(direction);
            if (handledFluidTargets.contains(neighbour)) {
                continue;
            }
            BlockState state = minecraft.level.getBlockState(neighbour);
            if (!isDrainableFluid(state, state.getFluidState()) || !isWithinActionRange(minecraft.player, neighbour)) {
                continue;
            }
            boolean inProjection = PlacementQueryHelper.isInsideEnabledPlacement(neighbour);
            if (inProjection && (schematicWorld == null || !shouldClear(schematicWorld.getBlockState(neighbour), state))) {
                // A fluid explicitly required by the schematic remains untouched.
                continue;
            }
            handledFluidTargets.add(neighbour.immutable());
            fluidBoundaryTargets.addLast(new FluidQueueTarget(neighbour.immutable(), inProjection));
        }
    }

    private void beginFluidQueue() {
        queuedFluidFill = true;
        fluidBoundaryTargets.clear();
        handledFluidTargets.clear();
    }

    private void endFluidQueue() {
        queuedFluidFill = false;
        fluidBoundaryTargets.clear();
        handledFluidTargets.clear();
    }

    private Optional<Candidate> findCandidate(Minecraft minecraft, boolean fluidOnly) {
        // The view-trace mode matches Litematica's exact Easy Place target selection. The default
        // range mode is deliberately more hands-off: one left-click advances the safe clear queue.
        if (config.miningUseViewTarget) {
            return findRayTracedCandidate(minecraft, fluidOnly);
        }
        return findNearestCandidate(minecraft, fluidOnly, fluidOnly);
    }

    private Optional<Candidate> findRayTracedCandidate(Minecraft minecraft, boolean fluidOnly) {
        Player player = minecraft.player;
        RayTraceUtils.RayTraceWrapper schematicTrace = RayTraceUtils.getFurthestSchematicWorldTraceBeforeVanilla(
                minecraft.level, player, getEffectiveSearchRange(player));

        if (schematicTrace != null && schematicTrace.getBlockHitResult() != null) {
            Optional<Candidate> schematicCandidate = candidateAt(minecraft, schematicTrace.getBlockHitResult(), fluidOnly);
            if (schematicCandidate.isPresent()) {
                return schematicCandidate;
            }
        }

        // Projected air has no collision box and is consequently absent from a schematic trace.
        // The vanilla crosshair result is the Litematica-compatible fallback for removing it.
        if (minecraft.hitResult instanceof BlockHitResult vanillaHit) {
            return candidateAt(minecraft, vanillaHit, fluidOnly);
        }
        return Optional.empty();
    }

    private Optional<Candidate> candidateAt(Minecraft minecraft, BlockHitResult hit, boolean fluidOnly) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        Player player = minecraft.player;
        BlockPos pos = hit.getBlockPos();
        if (!isWithinActionRange(player, pos) || !PlacementQueryHelper.isInsideEnabledPlacement(pos)) {
            return Optional.empty();
        }

        BlockState planned = schematicWorld.getBlockState(pos);
        BlockState actual = realWorld.getBlockState(pos);
        FluidState fluid = actual.getFluidState();
        if (fluidOnly) {
            if (!isDrainableFluid(actual, fluid) || !shouldClear(planned, actual)) {
                return Optional.empty();
            }
            Optional<BlockHitResult> placeHit = findPlacementHit(realWorld, pos, player);
            if (placeHit.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new Candidate(pos.immutable(), actual, hit.getDirection(), 0.0D, placeHit.get()));
        }
        if (!fluid.isEmpty() || actual.isAir() || !shouldClear(planned, actual)
                || isProtected(actual) || isUnbreakableForPlayer(realWorld, pos, actual, player)) {
            return Optional.empty();
        }
        return Optional.of(new Candidate(pos.immutable(), actual, hit.getDirection(), 0.0D, null));
    }

    /** One-click range selection, matching the convenience-oriented placement controller. */
    private Optional<Candidate> findNearestCandidate(Minecraft minecraft, boolean fluidOnly, boolean requirePlacementHit) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        Player player = minecraft.player;
        BlockPos center = player.blockPosition();
        double searchRange = getEffectiveSearchRange(player);
        int radius = (int) Math.ceil(searchRange);
        double maxDistanceSquared = searchRange * searchRange;
        Vec3 eye = player.getEyePosition();
        int worldMinY = realWorld.getMinY();
        int worldMaxY = realWorld.getMaxY();
        Comparator<Candidate> ordering = targetOrdering();

        Candidate best = null;
        for (IntBoundingBox box : PlacementQueryHelper.getRelevantPlacementBoxes(center, radius)) {
            int minX = Math.max(box.minX(), center.getX() - radius);
            int minY = Math.max(Math.max(box.minY(), center.getY() - radius), worldMinY);
            int minZ = Math.max(box.minZ(), center.getZ() - radius);
            int maxX = Math.min(box.maxX(), center.getX() + radius);
            int maxY = Math.min(Math.min(box.maxY(), center.getY() + radius), worldMaxY);
            int maxZ = Math.min(box.maxZ(), center.getZ() + radius);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        pos.set(x, y, z);
                        double playerDeltaX = pos.getX() + 0.5D - eye.x;
                        double playerDeltaY = pos.getY() + 0.5D - eye.y;
                        double playerDeltaZ = pos.getZ() + 0.5D - eye.z;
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
                        BlockHitResult placementHit = null;
                        if (fluidOnly) {
                            if (handledFluidTargets.contains(pos) || !isDrainableFluid(actual, fluid)
                                    || !shouldClear(planned, actual)) {
                                continue;
                            }
                            if (requirePlacementHit) {
                                Optional<BlockHitResult> hit = findPlacementHit(realWorld, pos, player);
                                if (hit.isEmpty()) {
                                    continue;
                                }
                                placementHit = hit.get();
                            }
                        } else {
                            if (!fluid.isEmpty() || actual.isAir() || !shouldClear(planned, actual)
                                    || isProtected(actual) || isUnbreakableForPlayer(realWorld, pos, actual, player)) {
                                continue;
                            }
                        }

                        Candidate next = new Candidate(pos.immutable(), actual, faceTowardsPlayer(player, pos),
                                distanceSquared, placementHit);
                        if (best == null || ordering.compare(next, best) < 0) {
                            best = next;
                        }
                    }
                }
            }
        }

        return Optional.ofNullable(best);
    }

    private static boolean isUnbreakableForPlayer(Level world, BlockPos pos, BlockState state, Player player) {
        return !player.getAbilities().instabuild && state.getDestroySpeed(world, pos) < 0.0F;
    }

    private Comparator<Candidate> targetOrdering() {
        // Minecraft's world axes are East = +X and North = -Z. Scanning each top layer from its
        // north-east corner to its south-west corner gives a stable excavation queue: rows run
        // east-to-west, then advance north-to-south, before moving down to the next layer.
        return Comparator.comparingInt((Candidate candidate) -> -candidate.pos().getY())
                .thenComparingInt(candidate -> candidate.pos().getZ())
                .thenComparingInt(candidate -> -candidate.pos().getX())
                .thenComparingDouble(Candidate::distanceSquared);
    }

    private boolean canDrain(FluidState state) {
        return (config.drainWater && state.is(FluidTags.WATER))
                || (config.drainLava && state.is(FluidTags.LAVA));
    }

    /**
     * Safety guard for unattended fluid work. It deliberately makes no movement or emergency
     * placement packets: a client-only mod cannot reliably save a falling player on every server.
     * Instead it refuses nearby lava work before the player's footing is compromised.
     */
    private FluidSafetyFailure getFluidSafetyFailure(Minecraft minecraft, BlockPos target, boolean targetWasLava) {
        if (!config.lavaSafetyEnabled || minecraft.player == null || minecraft.level == null) {
            return FluidSafetyFailure.NONE;
        }
        Player player = minecraft.player;
        Level world = minecraft.level;
        if (isPlayerTouchingLava(world, player)) {
            return FluidSafetyFailure.PLAYER_TOUCHING_LAVA;
        }
        if (target != null && isSupportingPlayerFeet(player, target)) {
            return FluidSafetyFailure.UNSTABLE_FOOTING;
        }
        if (!targetWasLava) {
            return FluidSafetyFailure.NONE;
        }
        if (!hasStableFooting(world, player)) {
            return FluidSafetyFailure.UNSTABLE_FOOTING;
        }
        if (target != null && isInsideLavaSafetyBuffer(player, target)) {
            return FluidSafetyFailure.LAVA_TOO_CLOSE;
        }
        return FluidSafetyFailure.NONE;
    }

    private static boolean isPlayerTouchingLava(Level world, Player player) {
        if (player.isInLava()) {
            return true;
        }
        AABB box = player.getBoundingBox().inflate(0.01D);
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.floor(box.maxX);
        int minY = (int) Math.floor(box.minY);
        int maxY = (int) Math.floor(box.maxY);
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.floor(box.maxZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    if (world.getFluidState(pos).is(FluidTags.LAVA)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasStableFooting(Level world, Player player) {
        if (player.getAbilities().flying) {
            return true;
        }
        if (!player.onGround()) {
            return false;
        }
        AABB box = player.getBoundingBox();
        int supportY = (int) Math.floor(box.minY - 0.05D);
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.floor(box.maxX);
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.floor(box.maxZ);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                pos.set(x, supportY, z);
                BlockState state = world.getBlockState(pos);
                if (state.getFluidState().isEmpty() && !state.getCollisionShape(world, pos).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSupportingPlayerFeet(Player player, BlockPos target) {
        if (player.getAbilities().flying) {
            return false;
        }
        AABB box = player.getBoundingBox();
        int supportY = (int) Math.floor(box.minY - 0.05D);
        if (target.getY() != supportY) {
            return false;
        }
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.floor(box.maxX);
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.floor(box.maxZ);
        return target.getX() >= minX && target.getX() <= maxX
                && target.getZ() >= minZ && target.getZ() <= maxZ;
    }

    private boolean isInsideLavaSafetyBuffer(Player player, BlockPos target) {
        if (config.lavaSafetyRadius <= 0) {
            return false;
        }
        int footY = (int) Math.floor(player.getBoundingBox().minY);
        if (target.getY() < footY - 2 || target.getY() > footY + 1) {
            return false;
        }
        double dx = distanceToBlockInterval(player.getX(), target.getX());
        double dz = distanceToBlockInterval(player.getZ(), target.getZ());
        double radius = config.lavaSafetyRadius;
        return dx * dx + dz * dz <= radius * radius;
    }

    private static double distanceToBlockInterval(double coordinate, int blockCoordinate) {
        return Math.max(Math.max(blockCoordinate - coordinate, coordinate - (blockCoordinate + 1.0D)), 0.0D);
    }

    private void abortFluidForSafety(Minecraft minecraft, FluidSafetyFailure failure) {
        if (minecraft.gameMode != null && activeTarget != null) {
            minecraft.gameMode.stopDestroyBlock();
        }
        finish(minecraft);
        endFluidQueue();
        fluidSafetyLocked = true;
        if (minecraft.player != null) {
            String key = switch (failure) {
                case PLAYER_TOUCHING_LAVA -> "easiereasyplace.message.fluidSafety.touchingLava";
                case UNSTABLE_FOOTING -> "easiereasyplace.message.fluidSafety.unstableFooting";
                case LAVA_TOO_CLOSE -> "easiereasyplace.message.fluidSafety.lavaTooClose";
                case NONE -> "easiereasyplace.message.fluidSafety.stopped";
            };
            minecraft.player.sendOverlayMessage(Component.translatable(key).withStyle(ChatFormatting.RED));
        }
    }

    private boolean isDrainableFluid(BlockState state, FluidState fluid) {
        return (state.getBlock() == Blocks.WATER || state.getBlock() == Blocks.LAVA)
                && !fluid.isEmpty() && canDrain(fluid);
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
        if (actual.isAir() || !isWithinActionRange(minecraft.player, activeTarget)
                || (!activeFluidRecovery && !PlacementQueryHelper.isInsideEnabledPlacement(activeTarget))) {
            return false;
        }
        if (activeFluidRecovery) {
            return activeFluidRecoveryBlock != null && actual.is(activeFluidRecoveryBlock);
        }
        return actual.getFluidState().isEmpty()
                && !isProtected(actual)
                && !isUnbreakableForPlayer(minecraft.level, activeTarget, actual, minecraft.player)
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
     * A large work range is only a client-side search bound. When the default safety option is
     * on, the current server-synchronised player attribute caps that search.
     */
    private double getEffectiveSearchRange(Player player) {
        if (!config.respectServerInteractionRange) {
            return config.interactionRange;
        }
        return Math.min(config.interactionRange, player.blockInteractionRange());
    }

    private boolean isWithinActionRange(Player player, BlockPos pos) {
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > config.interactionRange * config.interactionRange) {
            return false;
        }
        return !config.respectServerInteractionRange || isWithinServerInteractionRange(player, pos);
    }

    /** Uses the same strict block-AABB reach test as the current vanilla player implementation. */
    private static boolean isWithinServerInteractionRange(Player player, BlockPos pos) {
        return player.isWithinBlockInteractionRange(pos, 0.0D);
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
        boolean requiresCorrectTool = blockState.requiresCorrectToolForDrops();
        ItemStack selectedStack = inventory.getItem(selected);
        boolean bestCorrect = !requiresCorrectTool || selectedStack.isCorrectToolForDrops(blockState);
        float bestSpeed = effectiveDestroySpeed(selectedStack, blockState);

        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (slot == selected) {
                continue;
            }
            ItemStack stack = inventory.getItem(slot);
            boolean correct = !requiresCorrectTool || stack.isCorrectToolForDrops(blockState);
            float speed = effectiveDestroySpeed(stack, blockState);
            if ((correct && !bestCorrect) || (correct == bestCorrect && speed > bestSpeed)) {
                bestCorrect = correct;
                bestSpeed = speed;
                bestSlot = slot;
            }
        }
        selectHotbarSlot(minecraft, bestSlot);
    }

    private static float effectiveDestroySpeed(ItemStack stack, BlockState blockState) {
        float baseSpeed = stack.getDestroySpeed(blockState);
        if (baseSpeed <= 1.0F) {
            return baseSpeed;
        }
        int efficiencyLevel = getEfficiencyLevel(stack);
        return efficiencyLevel > 0 ? baseSpeed + (efficiencyLevel * efficiencyLevel + 1) : baseSpeed;
    }

    private static int getEfficiencyLevel(ItemStack stack) {
        ItemEnchantments enchantments = stack.getEnchantments();
        for (Holder<Enchantment> holder : enchantments.keySet()) {
            if (holder.is(Enchantments.EFFICIENCY)) {
                return enchantments.getLevel(holder);
            }
        }
        return 0;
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
        double x = Math.abs(difference.x);
        double y = Math.abs(difference.y);
        double z = Math.abs(difference.z);
        if (x >= y && x >= z) {
            return difference.x >= 0.0D ? Direction.EAST : Direction.WEST;
        }
        if (y >= z) {
            return difference.y >= 0.0D ? Direction.UP : Direction.DOWN;
        }
        return difference.z >= 0.0D ? Direction.SOUTH : Direction.NORTH;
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
        endFluidQueue();
    }

    private void finish(Minecraft minecraft) {
        finish(minecraft, false);
    }

    private void finish(Minecraft minecraft, boolean keepSession) {
        if (!keepSession) {
            if (originalHotbarSlot >= 0 && config.restoreSelectedSlot && minecraft.player != null
                    && minecraft.getConnection() != null
                    && minecraft.player.getInventory().getSelectedSlot() == automaticallySelectedSlot) {
                minecraft.player.getInventory().setSelectedSlot(originalHotbarSlot);
                minecraft.getConnection().send(new ServerboundSetCarriedItemPacket(originalHotbarSlot));
            }
            originalHotbarSlot = -1;
            automaticallySelectedSlot = -1;
        }
        activeTarget = null;
        activeFace = null;
        activeFluidRecovery = false;
        activeFluidRecoveryBlock = null;
        activeFluidRecoveryWasLava = false;
        pendingFluidTarget = null;
        pendingFluidBlock = null;
        pendingFluidBoundaryTarget = false;
        pendingFluidWasLava = false;
        fluidWaitTicks = 0;
        if (!keepSession) {
            queuedMining = false;
        }
    }

    private record Candidate(BlockPos pos, BlockState actualState, Direction face, double distanceSquared,
                             BlockHitResult placementHit) {
    }

    private record FluidTargetSelection(Candidate candidate, boolean boundaryTarget, boolean expandsNeighbours,
                                        boolean queuedTarget) {
    }

    private record FluidQueueTarget(BlockPos pos, boolean projectionSeed) {
    }

    private enum FluidSafetyFailure {
        NONE,
        PLAYER_TOUCHING_LAVA,
        UNSTABLE_FOOTING,
        LAVA_TOO_CLOSE
    }

    private record FillMaterial(int slot, Block block) {
    }
}
