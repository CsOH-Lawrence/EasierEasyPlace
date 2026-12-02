package ses.csoh.easiereasyplace.mining;

import ses.csoh.easiereasyplace.config.EepConfig;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.litematica.util.RayTraceUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.util.IntBoundingBox;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.chat.Component;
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
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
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

    private final EepConfig config;
    private BlockPos activeTarget;
    private Direction activeFace;
    private boolean activeFluidRecovery;
    private Block activeFluidRecoveryBlock;
    /** Remembers whether the temporary filler replaced lava, after the lava state itself is gone. */
    private boolean activeFluidRecoveryWasLava;
    private BlockPos pendingFluidTarget;
    private BlockPos pendingFluidRecoveryPos;
    private Block pendingFluidBlock;
    private FluidAnchor fluidAnchor;
    private boolean pendingFluidWasLava;
    private int fluidWaitTicks;
    private int originalHotbarSlot = -1;
    private int automaticallySelectedSlot = -1;
    private int cooldown;
    /** Once an automatic action starts, the same held press cannot break a vanilla crosshair block. */
    private boolean ownsAttackPress;
    private boolean attackReleased;
    private Level inputLevel;
    private Player inputPlayer;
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

    public boolean tryStart(Minecraft minecraft) {
        refreshConfigCache();
        updateAttackPress(minecraft);
        if (!canHandleGameInput(minecraft) || minecraft.hitResult instanceof EntityHitResult) {
            if (isHandlingAction()) {
                stop(minecraft);
            }
            return false;
        }
        if (isHandlingAction()) {
            ownsAttackPress = true;
            return true;
        }
        if (ownsAttackPress || fluidSafetyLocked) {
            return true;
        }
        // Easy mining is deliberately usable while looking away from the schematic, but never
        // steals a left-click that vanilla has identified as an entity attack or a GUI click.
        if (!canUseBase(minecraft)) {
            return false;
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
        updateAttackPress(minecraft);
        if (cooldown > 0) {
            cooldown--;
        }

        if (pendingFluidTarget != null) {
            tickPendingFluidFill(minecraft);
            return;
        }
        if (activeTarget == null) {
            // Starting a new queued target belongs to Minecraft.continueAttack(), where vanilla
            // normally advances block breaking.  Only discard the queue here after a release.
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
            return;
        }
        if (minecraft.screen != null) {
            // Closing an inventory must not leave the vanilla destroy manager holding a stale block.
            stop(minecraft);
            return;
        }

        if (minecraft.level.getBlockState(activeTarget).isAir()) {
            // Keep the queue state only after a completed normal mining action. A held left click
            // will select its next target on the following client tick.
            finish(minecraft, queuedMining && !activeFluidRecovery);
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
        boolean actionEnabled = activeFluidRecovery ? config.fluidFillEnabled
                : config.easyMiningEnabled && !config.fluidFillEnabled;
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
     * breaking.  Keeping progression here prevents an automatic target from being restarted by
     * the regular input loop and lets a held attack key re-arm when the player walks to a new area.
     */
    public boolean handleAttackTick(Minecraft minecraft, boolean attackKeyDown) {
        refreshConfigCache();
        updateAttackPress(minecraft);
        // Vanilla can pass false on the tick when startAttack already handled the click.
        boolean attackHeld = attackKeyDown || minecraft.options.keyAttack.isDown();
        if (!canHandleGameInput(minecraft) || minecraft.hitResult instanceof EntityHitResult) {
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
            return true;
        }

        if (pendingFluidTarget != null) {
            return true;
        }

        if (activeTarget != null) {
            if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null) {
                finish(minecraft);
                return true;
            }
            if (minecraft.level.getBlockState(activeTarget).isAir()) {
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
            boolean actionEnabled = activeFluidRecovery ? config.fluidFillEnabled
                    : config.easyMiningEnabled && !config.fluidFillEnabled;
            if (!actionEnabled || !isActiveTargetStillValid(minecraft)
                    || (config.requireAttackHeld && !attackHeld)) {
                stop(minecraft);
                // Do not leak this same held attack to the crosshair block after an automatic
                // target becomes invalid.
                return true;
            }

            minecraft.gameMode.continueDestroyBlock(activeTarget, activeFace);
            return true;
        }

        if (queuedFluidFill) {
            if (!attackHeld || !config.fluidFillEnabled || !canUseBase(minecraft)) {
                finish(minecraft);
                endFluidQueue();
                return ownsAttackPress;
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
            return started || ownsAttackPress || fluidSafetyLocked;
        }

        if (queuedMining) {
            if (!attackHeld || !config.easyMiningEnabled || config.fluidFillEnabled || !canUseBase(minecraft)) {
                finish(minecraft);
                return ownsAttackPress;
            }
            if (cooldown > 0) {
                return true;
            }

            boolean started = tryStartMining(minecraft);
            if (!started) {
                // The run has reached the end of the current reachable placement.  Restore the
                // original hotbar slot only now, not after each instantly-broken block.
                finish(minecraft);
            }
            return started || ownsAttackPress;
        }

        // startAttack() only fires for the initial click.  If the player keeps holding the key
        // after finishing one selection and walks to another, continueAttack() re-arms mining.
        if (!attackKeyDown || !config.easyMiningEnabled || config.fluidFillEnabled || !canUseBase(minecraft)) {
            return ownsAttackPress;
        }
        return (cooldown == 0 && tryStartMining(minecraft)) || ownsAttackPress;
    }

    public void onAttackKeyReleased() {
        attackReleased = true;
    }

    private static boolean canHandleGameInput(Minecraft minecraft) {
        return minecraft.screen == null && minecraft.mouseHandler.isMouseGrabbed();
    }

    private void updateAttackPress(Minecraft minecraft) {
        if (inputLevel != minecraft.level || inputPlayer != minecraft.player) {
            inputLevel = minecraft.level;
            inputPlayer = minecraft.player;
            // Targets and slot ownership belong to the previous world/player.
            originalHotbarSlot = -1;
            finish(minecraft);
            endFluidQueue();
            cooldown = 0;
            ownsAttackPress = false;
            fluidSafetyLocked = false;
        }
        boolean released = attackReleased || !minecraft.options.keyAttack.isDown();
        attackReleased = false;
        boolean inputUnavailable = minecraft.level == null || !canHandleGameInput(minecraft);
        if (released || inputUnavailable) {
            ownsAttackPress = false;
            fluidSafetyLocked = false;
            if (isHandlingAction() && (inputUnavailable || config.requireAttackHeld)) {
                stop(minecraft);
            } else if (!isHandlingAction() && (queuedMining || queuedFluidFill)) {
                finish(minecraft);
                endFluidQueue();
            }
        }
    }

    private boolean tryStartFluidFill(Minecraft minecraft) {
        FluidSafetyFailure initialSafetyFailure = getFluidSafetyFailure(minecraft, null, false);
        if (initialSafetyFailure != FluidSafetyFailure.NONE) {
            abortFluidForSafety(minecraft, initialSafetyFailure);
            return false;
        }
        // Do this first: without a usable hotbar material there is no reason to scan the schematic.
        Optional<FillMaterial> material = findFillMaterial(minecraft.player);
        if (material.isEmpty()) {
            return false;
        }
        while (true) {
            Optional<FluidTargetSelection> selection = findFluidTarget(minecraft);
            if (selection.isEmpty()) {
                return false;
            }
            FluidSafetyFailure safetyFailure = getFluidSafetyFailure(minecraft, selection.get().candidate().pos(),
                    selection.get().candidate().actualState().getFluidState().is(FluidTags.LAVA));
            if (safetyFailure != FluidSafetyFailure.NONE) {
                abortFluidForSafety(minecraft, safetyFailure);
                return false;
            }

            BlockPos fillPos = selection.get().candidate().pos();
            Block fillBlock = material.get().block();
            Optional<BlockHitResult> hit = findPlacementHit(minecraft.level, fillPos, minecraft.player);
            if (hit.isEmpty()) {
                // A water cell can be surrounded only by fluid. Skip it instead of making the
                // whole held run stop; other projected cells may still have a usable support face.
                acceptFluidTarget(selection.get(), minecraft);
                continue;
            }

            Optional<BlockPos> recoveryPos = findFluidRecoveryPosBeforePlacement(minecraft.level, fillPos, fillBlock);
            if (recoveryPos.isEmpty() || !canPlaceTemporaryFillAt(minecraft, recoveryPos.get())) {
                acceptFluidTarget(selection.get(), minecraft);
                continue;
            }
            boolean touchesLava = selection.get().candidate().actualState().getFluidState().is(FluidTags.LAVA)
                    || minecraft.level.getFluidState(recoveryPos.get()).is(FluidTags.LAVA);
            safetyFailure = getFluidSafetyFailure(minecraft, recoveryPos.get(), touchesLava);
            if (safetyFailure != FluidSafetyFailure.NONE) {
                abortFluidForSafety(minecraft, safetyFailure);
                return false;
            }

            if (cooldown > 0) {
                ownsAttackPress = true;
                return true;
            }
            selectHotbarSlot(minecraft, material.get().slot());
            InteractionResult result = minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, hit.get());
            if (!result.consumesAction()) {
                acceptFluidTarget(selection.get(), minecraft);
                continue;
            }
            // Interacting with a support block can consume the click without placing anything.
            if (!minecraft.level.getBlockState(fillPos).is(fillBlock)) {
                finish(minecraft);
                endFluidQueue();
                ownsAttackPress = true;
                return true;
            }

            minecraft.player.swing(InteractionHand.MAIN_HAND);
            acceptFluidTarget(selection.get(), minecraft);
            pendingFluidTarget = fillPos;
            pendingFluidRecoveryPos = recoveryPos.get();
            pendingFluidBlock = fillBlock;
            fluidAnchor = selection.get().anchor();
            pendingFluidWasLava = touchesLava;
            fluidWaitTicks = 0;
            ownsAttackPress = true;
            return true;
        }
    }

    private void tickPendingFluidFill(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.gameMode == null
                || minecraft.screen != null || !config.fluidFillEnabled || pendingFluidTarget == null
                || !isFluidAnchorCurrent(fluidAnchor, SchematicWorldHandler.getSchematicWorld())) {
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

        if (!isPendingFluidFillSettled(minecraft.level)) {
            if (fluidWaitTicks >= FLUID_SETTLE_TIMEOUT_TICKS) {
                finish(minecraft);
                endFluidQueue();
            }
            return;
        }
        BlockPos target = pendingFluidRecoveryPos;
        if (!isWithinActionRange(minecraft.player, target)) {
            // The block is real, but sending a destroy packet outside the advertised reach is undesirable.
            // Keep waiting so the player can approach it while still holding the use key.
            if (fluidWaitTicks >= FLUID_SETTLE_TIMEOUT_TICKS) {
                finish(minecraft);
                endFluidQueue();
            }
            return;
        }

        safetyFailure = getFluidSafetyFailure(minecraft, target, pendingFluidWasLava);
        if (safetyFailure != FluidSafetyFailure.NONE) {
            abortFluidForSafety(minecraft, safetyFailure);
            return;
        }
        BlockState actual = minecraft.level.getBlockState(target);
        if (isProtected(actual)) {
            finish(minecraft);
            endFluidQueue();
            return;
        }
        boolean filledLava = pendingFluidWasLava;
        pendingFluidTarget = null;
        pendingFluidRecoveryPos = null;
        pendingFluidBlock = null;
        pendingFluidWasLava = false;
        fluidWaitTicks = 0;
        beginMining(minecraft, target, actual, faceTowardsPlayer(minecraft.player, target), true, actual.getBlock(),
                filledLava);
    }

    private boolean beginMining(Minecraft minecraft, BlockPos target, BlockState actual, Direction face,
                                boolean fluidRecovery, Block recoveryBlock, boolean recoveryWasLava) {
        selectBestTool(minecraft, actual);
        // Fast tools (for example Efficiency V shovel on dirt) can finish in startDestroyBlock()
        // itself.  A per-target delay would then dominate the run and make it look as if each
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
        ownsAttackPress = true;
        minecraft.player.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private boolean canUseBase(Minecraft minecraft) {
        return minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null
                && SchematicWorldHandler.getSchematicWorld() != null
                && hasEnabledPlacement();
    }

    private Optional<Candidate> findMiningTarget(Minecraft minecraft) {
        return findCandidate(minecraft, false);
    }

    private boolean tryStartMining(Minecraft minecraft) {
        return findMiningTarget(minecraft)
                .map(target -> {
                    if (cooldown > 0) {
                        queuedMining = true;
                        ownsAttackPress = true;
                        return true;
                    }
                    return beginMining(minecraft, target.pos(), target.actualState(), target.face(), false, null, false);
                })
                .orElse(false);
    }

    private Optional<FluidTargetSelection> findFluidTarget(Minecraft minecraft) {
        // Boundary targets are processed before the next projected seed. They are deliberately
        // one block away from a seed only; this prevents a whole connected ocean from becoming an
        // unbounded flood-fill operation.
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        if (schematicWorld == null) {
            return Optional.empty();
        }
        while (!fluidBoundaryTargets.isEmpty()) {
            FluidQueueTarget queuedTarget = fluidBoundaryTargets.peekFirst();
            if (isFluidAnchorCurrent(queuedTarget.anchor(), schematicWorld)) {
                Optional<Candidate> candidate = boundaryFluidCandidate(minecraft, queuedTarget.pos());
                if (candidate.isPresent()) {
                    BlockPos pos = queuedTarget.pos();
                    if (!isInsideEnabledPlacement(pos)) {
                        return Optional.of(new FluidTargetSelection(candidate.get(), queuedTarget.anchor(), true));
                    }
                    BlockState planned = schematicWorld.getBlockState(pos);
                    if (shouldClear(planned, candidate.get().actualState())) {
                        return Optional.of(new FluidTargetSelection(candidate.get(), new FluidAnchor(pos, planned), true));
                    }
                }
            }
            fluidBoundaryTargets.removeFirst();
        }

        return findNearestCandidate(minecraft, true)
                .map(candidate -> new FluidTargetSelection(candidate,
                        new FluidAnchor(candidate.pos(), schematicWorld.getBlockState(candidate.pos())), false));
    }

    private static boolean isFluidAnchorCurrent(FluidAnchor anchor, Level schematicWorld) {
        return anchor != null && schematicWorld != null && isInsideEnabledPlacement(anchor.pos())
                && schematicWorld.getBlockState(anchor.pos()).equals(anchor.planned());
    }

    private Optional<Candidate> boundaryFluidCandidate(Minecraft minecraft, BlockPos pos) {
        Player player = minecraft.player;
        BlockState actual = minecraft.level.getBlockState(pos);
        FluidState fluid = actual.getFluidState();
        if (!isDrainableFluid(actual, fluid) || !isWithinActionRange(player, pos)) {
            return Optional.empty();
        }
        double deltaX = pos.getX() + 0.5D - player.getX();
        double deltaY = pos.getY() + 0.5D - player.getY();
        double deltaZ = pos.getZ() + 0.5D - player.getZ();
        return Optional.of(new Candidate(pos.immutable(), actual, faceTowardsPlayer(player, pos),
                deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ));
    }

    private void acceptFluidTarget(FluidTargetSelection selection, Minecraft minecraft) {
        BlockPos pos = selection.candidate().pos();
        handledFluidTargets.add(pos);
        if (selection.queuedTarget()) {
            fluidBoundaryTargets.removeFirst();
        }
        if (!pos.equals(selection.anchor().pos())) {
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
            FluidAnchor anchor = selection.anchor();
            if (isInsideEnabledPlacement(neighbour)) {
                if (schematicWorld == null) {
                    continue;
                }
                BlockState planned = schematicWorld.getBlockState(neighbour);
                if (!shouldClear(planned, state)) {
                    continue;
                }
                anchor = new FluidAnchor(neighbour, planned);
            }
            handledFluidTargets.add(neighbour.immutable());
            fluidBoundaryTargets.addLast(new FluidQueueTarget(neighbour.immutable(), anchor));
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
        return findNearestCandidate(minecraft, fluidOnly);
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
        if (hit.getType() != HitResult.Type.BLOCK) {
            return Optional.empty();
        }
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        Player player = minecraft.player;
        BlockPos pos = hit.getBlockPos();
        if (!isWithinActionRange(player, pos) || !isInsideEnabledPlacement(pos)) {
            return Optional.empty();
        }

        BlockState planned = schematicWorld.getBlockState(pos);
        BlockState actual = realWorld.getBlockState(pos);
        FluidState fluid = actual.getFluidState();
        if (fluidOnly) {
            if (!isDrainableFluid(actual, fluid) || !shouldClear(planned, actual)) {
                return Optional.empty();
            }
        } else if (!fluid.isEmpty() || actual.isAir() || !shouldClear(planned, actual) || isProtected(actual)) {
            return Optional.empty();
        }
        return Optional.of(new Candidate(pos.immutable(), actual, hit.getDirection(), 0.0D));
    }

    /** One-click range selection, matching the convenience-oriented placement controller. */
    private Optional<Candidate> findNearestCandidate(Minecraft minecraft, boolean fluidOnly) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        Player player = minecraft.player;
        BlockPos center = player.blockPosition();
        double searchRange = getEffectiveSearchRange(player);
        int radius = (int) Math.ceil(searchRange);
        double maxDistanceSquared = searchRange * searchRange;
        double playerX = player.getX();
        double playerY = player.getY();
        double playerZ = player.getZ();
        Comparator<Candidate> ordering = targetOrdering();

        Candidate best = null;
        for (IntBoundingBox box : getRelevantPlacementBoxes(center, radius)) {
            int minX = Math.max(box.minX(), center.getX() - radius);
            int minY = Math.max(box.minY(), center.getY() - radius);
            int minZ = Math.max(box.minZ(), center.getZ() - radius);
            int maxX = Math.min(box.maxX(), center.getX() + radius);
            int maxY = Math.min(box.maxY(), center.getY() + radius);
            int maxZ = Math.min(box.maxZ(), center.getZ() + radius);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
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
                        if (handledFluidTargets.contains(pos) || !isDrainableFluid(actual, fluid)
                                || !shouldClear(planned, actual)) {
                            continue;
                        }
                    } else {
                        if (!fluid.isEmpty() || actual.isAir() || !shouldClear(planned, actual) || isProtected(actual)) {
                            continue;
                        }
                    }

                        Candidate next = new Candidate(pos.immutable(), actual, faceTowardsPlayer(player, pos),
                                distanceSquared);
                    if (best == null || ordering.compare(next, best) < 0) {
                        best = next;
                    }
                }
            }
        }
        }

        return Optional.ofNullable(best);
    }

    /**
     * Query Litematica's placement-part index first, then only inspect blocks inside enabled
     * projected boxes. This avoids an O(range^3) scan of empty world space at large work ranges.
     */
    private static List<IntBoundingBox> getRelevantPlacementBoxes(BlockPos center, int radius) {
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        if (manager == null) {
            return List.of();
        }

        int minX = center.getX() - radius;
        int minY = center.getY() - radius;
        int minZ = center.getZ() - radius;
        int maxX = center.getX() + radius;
        int maxY = center.getY() + radius;
        int maxZ = center.getZ() + radius;
        int minChunkX = minX >> 4;
        int maxChunkX = maxX >> 4;
        int minChunkZ = minZ >> 4;
        int maxChunkZ = maxZ >> 4;
        Set<IntBoundingBox> boxes = new HashSet<>();

        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                for (SchematicPlacementManager.PlacementPart part : manager.getPlacementPartsInChunk(chunkX, chunkZ)) {
                    if (!part.getPlacement().isEnabled()
                            || !part.getPlacement().getEnabledRelativeSubRegionPlacements()
                                    .containsKey(part.getSubRegionName())) {
                        continue;
                    }
                    IntBoundingBox box = part.getBox();
                    if (box.maxX() >= minX && box.minX() <= maxX
                            && box.maxY() >= minY && box.minY() <= maxY
                            && box.maxZ() >= minZ && box.minZ() <= maxZ) {
                        boxes.add(box);
                    }
                }
            }
        }
        return new ArrayList<>(boxes);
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
        if (!targetWasLava) {
            return FluidSafetyFailure.NONE;
        }
        if (!hasStableFooting(world, player)) {
            return FluidSafetyFailure.UNSTABLE_FOOTING;
        }
        if (target != null && (canSupportPlayer(player, target) || isInsideLavaSafetyBuffer(player, target))) {
            return FluidSafetyFailure.LAVA_TOO_CLOSE;
        }
        return FluidSafetyFailure.NONE;
    }

    private static boolean isPlayerTouchingLava(Level world, Player player) {
        BlockPos feet = BlockPos.containing(player.getX(), player.getBoundingBox().minY + 0.01D, player.getZ());
        return player.isInLava() || world.getFluidState(feet).is(FluidTags.LAVA)
                || world.getFluidState(feet.above()).is(FluidTags.LAVA)
                || world.getFluidState(feet.above(2)).is(FluidTags.LAVA);
    }

    private static boolean hasStableFooting(Level world, Player player) {
        if (player.getAbilities().flying) {
            return true;
        }
        BlockPos support = BlockPos.containing(player.getX(), player.getBoundingBox().minY - 0.05D, player.getZ());
        BlockState state = world.getBlockState(support);
        return state.getFluidState().isEmpty() && !state.getCollisionShape(world, support).isEmpty();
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

    private static boolean canSupportPlayer(Player player, BlockPos target) {
        var box = player.getBoundingBox();
        return !player.getAbilities().flying && target.getY() == (int) Math.floor(box.minY - 0.05D)
                && target.getX() + 1.0D > box.minX && target.getX() < box.maxX
                && target.getZ() + 1.0D > box.minZ && target.getZ() < box.maxZ;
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
            minecraft.player.sendOverlayMessage(Component.translatable(key));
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
                || (!activeFluidRecovery && !isInsideEnabledPlacement(activeTarget))) {
            return false;
        }
        if (activeFluidRecovery) {
            return isFluidAnchorCurrent(fluidAnchor, schematicWorld)
                    && activeFluidRecoveryBlock != null && actual.is(activeFluidRecoveryBlock) && !isProtected(actual);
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
                if (block != Blocks.AIR && !isProtected(block.defaultBlockState())) {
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

    private static Optional<BlockPos> findFluidRecoveryPosBeforePlacement(Level world, BlockPos fillPos, Block fillBlock) {
        if (!(fillBlock instanceof FallingBlock)) {
            return Optional.of(fillPos);
        }

        // The first obstruction is the floor, even if it is made of the same material as the fill.
        for (int depth = 0; depth <= FLUID_FALL_SCAN_DEPTH; depth++) {
            BlockPos pos = fillPos.below(depth);
            if (!FallingBlock.isFree(world.getBlockState(pos))) {
                return Optional.empty();
            }
            if (!FallingBlock.isFree(world.getBlockState(pos.below()))) {
                return Optional.of(pos);
            }
        }
        return Optional.empty();
    }

    private boolean isPendingFluidFillSettled(Level world) {
        return pendingFluidRecoveryPos != null && pendingFluidBlock != null
                && world.getBlockState(pendingFluidRecoveryPos).is(pendingFluidBlock)
                && (!(pendingFluidBlock instanceof FallingBlock)
                        || !FallingBlock.isFree(world.getBlockState(pendingFluidRecoveryPos.below())));
    }

    private boolean canPlaceTemporaryFillAt(Minecraft minecraft, BlockPos pos) {
        if (!isWithinActionRange(minecraft.player, pos)) {
            return false;
        }
        BlockState actual = minecraft.level.getBlockState(pos);
        if (actual.isAir()) {
            return true;
        }
        if (!isDrainableFluid(actual, actual.getFluidState())) {
            return false;
        }
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        return !isInsideEnabledPlacement(pos)
                || (schematicWorld != null && shouldClear(schematicWorld.getBlockState(pos), actual));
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

    /**
     * A schematic world returns air both for projected air and for coordinates that do not belong
     * to a placement.  Only placement parts distinguish those cases.  Without this guard, an
     * unloaded/empty schematic would make every nearby world block look removable.
     */
    private static boolean isInsideEnabledPlacement(BlockPos pos) {
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        if (manager == null) {
            return false;
        }
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        return manager.getPlacementPartsInChunk(chunkX, chunkZ).stream()
                .anyMatch(part -> part.getPlacement().isEnabled()
                        && part.getPlacement().getEnabledRelativeSubRegionPlacements()
                                .containsKey(part.getSubRegionName())
                        && part.getBox().containsPos(pos));
    }

    /** Avoids a full cube scan when Litematica has no enabled, visible sub-region at all. */
    private static boolean hasEnabledPlacement() {
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        return manager != null && manager.getAllSchematicsPlacements().stream()
                .anyMatch(placement -> placement.isEnabled()
                        && !placement.getEnabledRelativeSubRegionPlacements().isEmpty());
    }

    private void selectBestTool(Minecraft minecraft, BlockState blockState) {
        if (!config.autoSelectTool || minecraft.player == null) {
            return;
        }

        Inventory inventory = minecraft.player.getInventory();
        int selected = inventory.getSelectedSlot();
        int bestSlot = selected;
        boolean needsHarvestTool = blockState.requiresCorrectToolForDrops();
        ItemStack selectedStack = inventory.getItem(selected);
        float bestSpeed = needsHarvestTool && !selectedStack.isCorrectToolForDrops(blockState)
                ? -1.0F : selectedStack.getDestroySpeed(blockState);

        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (needsHarvestTool && !stack.isCorrectToolForDrops(blockState)) {
                continue;
            }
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

    private void finish(Minecraft minecraft, boolean keepQueuedMining) {
        if (!keepQueuedMining) {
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
        pendingFluidRecoveryPos = null;
        pendingFluidBlock = null;
        fluidAnchor = null;
        pendingFluidWasLava = false;
        fluidWaitTicks = 0;
        if (!keepQueuedMining) {
            queuedMining = false;
        }
    }

    private record Candidate(BlockPos pos, BlockState actualState, Direction face, double distanceSquared) {
    }

    private record FluidTargetSelection(Candidate candidate, FluidAnchor anchor, boolean queuedTarget) {
    }

    private record FluidQueueTarget(BlockPos pos, FluidAnchor anchor) {
    }

    private record FluidAnchor(BlockPos pos, BlockState planned) {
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
