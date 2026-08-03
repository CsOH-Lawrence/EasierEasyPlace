package ses.csoh.easiereasyplace.placement;

import ses.csoh.easiereasyplace.config.EepConfig;
import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import fi.dy.masa.litematica.util.PlacementHandler;
import fi.dy.masa.litematica.util.EasyPlaceUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Projection-driven placement which deliberately uses the normal multiplayer interaction manager.
 * The server remains the source of truth for range, permissions, item consumption and block state.
 */
public final class EasyPlacementController {
    private static final double INTERACTION_RANGE_TOLERANCE = 1.0D;

    private final EepConfig config;
    private int cooldown;

    public EasyPlacementController(EepConfig config) {
        this.config = config;
    }

    /** Handles one right-click when a valid projected placement can be found. */
    public boolean tryStart(Minecraft minecraft) {
        if (cooldown > 0 || !config.easyPlacementEnabled || !canUse(minecraft)) {
            return false;
        }

        return findPlacement(minecraft)
                .map(candidate -> place(minecraft, candidate))
                .orElse(false);
    }

    public void tick() {
        if (cooldown > 0) {
            cooldown--;
        }
    }

    private boolean canUse(Minecraft minecraft) {
        return minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null
                && SchematicWorldHandler.getSchematicWorld() != null;
    }

    private Optional<PlacementCandidate> findPlacement(Minecraft minecraft) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        LocalPlayer player = minecraft.player;
        BlockPos center = player.blockPosition();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        double searchRange = getEffectiveSearchRange(player);
        double maxDistanceSquared = searchRange * searchRange;
        int radius = (int) Math.ceil(searchRange);
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Map<Block, Optional<PlaceMaterial>> materials = new HashMap<>();

        PlacementCandidate best = null;
        for (int x = -radius; x <= radius; x++) {
            for (int y = -radius; y <= radius; y++) {
                for (int z = -radius; z <= radius; z++) {
                    pos.set(center.getX() + x, center.getY() + y, center.getZ() + z);
                    Vec3 targetCenter = Vec3.atCenterOf(pos);
                    double distanceSquared = eye.distanceToSqr(targetCenter);
                    if (distanceSquared > maxDistanceSquared || !isWithinActionRange(player, pos)) {
                        continue;
                    }

                    BlockState planned = schematicWorld.getBlockState(pos);
                    BlockState actual = realWorld.getBlockState(pos);
                    // Do not overwrite a normal block.  Removing mismatches remains the explicit
                    // responsibility of easy mining; only air and fluid cells are placement targets.
                    if (planned.isAir() || planned.equals(actual)
                            || (!actual.isAir() && actual.getFluidState().isEmpty())) {
                        continue;
                    }
                    // Vanilla recalculates rail connections from neighbouring rails.  Only the V3 protocol
                    // can encode an exact rail shape, so refusing the target is safer than placing a wrong rail.
                    if (shouldUseStatePatch(planned) && isRailState(planned) && !hasV3PlacementProtocol()) {
                        continue;
                    }

                    Optional<PlaceMaterial> material = materials.computeIfAbsent(planned.getBlock(),
                            block -> findMaterial(player, block));
                    if (material.isEmpty()) {
                        continue;
                    }
                    Optional<BlockHitResult> hit = findPlacementHit(realWorld, schematicWorld, pos, planned, player);
                    if (hit.isEmpty()) {
                        continue;
                    }

                    double eyeDistance = Math.sqrt(distanceSquared);
                    double alignment = eyeDistance > 0.0D
                            ? targetCenter.subtract(eye).dot(look) / eyeDistance
                            : 1.0D;
                    PlacementCandidate candidate = new PlacementCandidate(pos.immutable(), planned, material.get(),
                            hit.get(), distanceSquared, alignment);
                    if (best == null || compareCandidates(candidate, best) < 0) {
                        best = candidate;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private int compareCandidates(PlacementCandidate first, PlacementCandidate second) {
        Comparator<PlacementCandidate> comparator = switch (config.targetPriority) {
            case NEAREST -> Comparator.comparingDouble(PlacementCandidate::distanceSquared);
            case LOOK_DIRECTION -> Comparator.comparingDouble((PlacementCandidate candidate) -> -candidate.lookAlignment())
                    .thenComparingDouble(PlacementCandidate::distanceSquared);
        };
        return comparator.compare(first, second);
    }

    private Optional<PlaceMaterial> findMaterial(LocalPlayer player, Block requiredBlock) {
        Inventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        if (!config.autoSelectPlacementBlock) {
            ItemStack stack = inventory.getItem(selected);
            return Block.byItem(stack.getItem()) == requiredBlock
                    ? Optional.of(new PlaceMaterial(selected))
                    : Optional.empty();
        }

        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && Block.byItem(stack.getItem()) == requiredBlock) {
                return Optional.of(new PlaceMaterial(slot));
            }
        }
        return Optional.empty();
    }

    private Optional<BlockHitResult> findPlacementHit(Level realWorld, Level schematicWorld, BlockPos target,
                                                        BlockState planned, LocalPlayer player) {
        if (shouldUseStatePatch(planned)) {
            return findStatePatchedHit(realWorld, schematicWorld, target, planned, player);
        }

        Direction facing = getPlannedFacing(planned);
        if (facing != null) {
            Optional<BlockHitResult> preferred = trySupport(realWorld, schematicWorld, target, planned, player,
                    facing.getOpposite(), false);
            if (preferred.isPresent()) {
                return preferred;
            }
        }
        for (Direction direction : Direction.values()) {
            if (direction == (facing == null ? null : facing.getOpposite())) {
                continue;
            }
            Optional<BlockHitResult> hit = trySupport(realWorld, schematicWorld, target, planned, player, direction, false);
            if (hit.isPresent()) {
                return hit;
            }
        }
        return Optional.empty();
    }

    private Optional<BlockHitResult> findStatePatchedHit(Level realWorld, Level schematicWorld, BlockPos target,
                                                           BlockState planned, LocalPlayer player) {
        if (isRailState(planned)) {
            // Rails require a block below them. Clicking any horizontal rail neighbour can make vanilla join tracks.
            return trySupport(realWorld, schematicWorld, target, planned, player, Direction.DOWN, true);
        }

        if (planned.hasProperty(BlockStateProperties.ATTACH_FACE)) {
            Direction supportDirection = getAttachmentSupportDirection(planned);
            return supportDirection == null
                    ? Optional.empty()
                    : trySupport(realWorld, schematicWorld, target, planned, player, supportDirection, true);
        }

        if (isStairState(planned)) {
            Direction facing = getPlannedFacing(planned);
            Direction preferredDirection = facing != null && facing.getAxis().isHorizontal()
                    ? facing.getOpposite()
                    : null;
            if (preferredDirection != null) {
                Optional<BlockHitResult> preferred = trySupport(realWorld, schematicWorld, target, planned, player,
                        preferredDirection, true);
                if (preferred.isPresent()) {
                    return preferred;
                }
            }

            // A top stair needs a side hit above the halfway line.  Placing it on a floor block would always
            // create the bottom half, so wait until an appropriate projected side support exists.
            for (Direction direction : Direction.values()) {
                if (!direction.getAxis().isHorizontal() || direction == preferredDirection) {
                    continue;
                }
                Optional<BlockHitResult> sideHit = trySupport(realWorld, schematicWorld, target, planned, player,
                        direction, true);
                if (sideHit.isPresent()) {
                    return sideHit;
                }
            }
            if (planned.getValue(BlockStateProperties.HALF) == Half.BOTTOM) {
                return trySupport(realWorld, schematicWorld, target, planned, player, Direction.DOWN, true);
            }
        }

        return Optional.empty();
    }

    private Optional<BlockHitResult> trySupport(Level realWorld, Level schematicWorld, BlockPos target,
                                                 BlockState planned, LocalPlayer player, Direction offsetFromTarget,
                                                 boolean statePatch) {
        BlockPos support = target.relative(offsetFromTarget);
        BlockState plannedSupport = schematicWorld.getBlockState(support);
        BlockState actualSupport = realWorld.getBlockState(support);
        Direction face = offsetFromTarget.getOpposite();
        if (plannedSupport.isAir() || !plannedSupport.equals(actualSupport) || !actualSupport.getFluidState().isEmpty()
                || !actualSupport.isFaceSturdy(realWorld, support, face)
                || !isWithinActionRange(player, target) || !isWithinActionRange(player, support)) {
            return Optional.empty();
        }

        Vec3 hitPosition = getHitPosition(support, face, planned, statePatch);
        return Optional.of(new BlockHitResult(applyPlacementProtocol(target, planned, hitPosition, statePatch),
                face, support, false));
    }

    private static Vec3 getHitPosition(BlockPos support, Direction face, BlockState planned, boolean statePatch) {
        double x = support.getX() + 0.5D;
        double y = support.getY() + 0.5D;
        double z = support.getZ() + 0.5D;
        switch (face) {
            case DOWN -> y = support.getY();
            case UP -> y = support.getY() + 1.0D;
            case NORTH -> z = support.getZ();
            case SOUTH -> z = support.getZ() + 1.0D;
            case WEST -> x = support.getX();
            case EAST -> x = support.getX() + 1.0D;
        }
        if (statePatch && planned.hasProperty(BlockStateProperties.HALF) && face.getAxis().isHorizontal()) {
            y = support.getY() + (planned.getValue(BlockStateProperties.HALF) == Half.TOP ? 0.75D : 0.25D);
        }
        return new Vec3(x, y, z);
    }

    private Vec3 applyPlacementProtocol(BlockPos target, BlockState planned, Vec3 hitPosition, boolean statePatch) {
        if (!config.useLitematicaPlacementProtocol && !statePatch) {
            return hitPosition;
        }
        EasyPlaceProtocol protocol = PlacementHandler.getEffectiveProtocolVersion();
        return switch (protocol) {
            case V2 -> EasyPlaceUtils.applyCarpetProtocolHitVec(target, planned, hitPosition);
            case V3 -> EasyPlaceUtils.applyPlacementProtocolV3(target, planned, hitPosition);
            default -> hitPosition;
        };
    }

    private boolean place(Minecraft minecraft, PlacementCandidate candidate) {
        LocalPlayer player = minecraft.player;
        int originalSlot = player.getInventory().getSelectedSlot();
        selectHotbarSlot(minecraft, candidate.material().slot());

        boolean statePatch = shouldUseStatePatch(candidate.planned());
        PlacementLook placementLook = config.rotatePlacementToMatchSchematic || statePatch
                ? getPlacementLook(player, candidate.planned(), statePatch)
                : null;
        if (placementLook != null) {
            sendLook(player, placementLook.yaw(), placementLook.pitch());
        }

        InteractionResult result = minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, candidate.hit());
        if (placementLook != null) {
            sendLook(player, player.getYRot(), player.getXRot());
        }
        if (config.restoreSelectedSlot && player.getInventory().getSelectedSlot() == candidate.material().slot()) {
            selectHotbarSlot(minecraft, originalSlot);
        }
        if (!result.consumesAction()) {
            return false;
        }

        player.swing(InteractionHand.MAIN_HAND);
        cooldown = config.placementCooldownTicks;
        return true;
    }

    private static Direction getPlannedFacing(BlockState state) {
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.getValue(BlockStateProperties.FACING);
        }
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        }
        return null;
    }

    /** For placement-sensitive blocks, apply the server rotation without moving or rotating the local camera. */
    private static PlacementLook getPlacementLook(LocalPlayer player, BlockState state, boolean statePatch) {
        Direction desiredFacing = getPlannedFacing(state);
        if (desiredFacing == null && statePatch && isRailState(state)) {
            desiredFacing = getRailPlacementFacing(state.getValue(BlockStateProperties.RAIL_SHAPE));
        }
        if (desiredFacing == null) {
            return null;
        }
        return switch (desiredFacing) {
            case UP -> new PlacementLook(player.getYRot(), -90.0F);
            case DOWN -> new PlacementLook(player.getYRot(), 90.0F);
            default -> new PlacementLook(desiredFacing.getOpposite().toYRot(), player.getXRot());
        };
    }

    private boolean shouldUseStatePatch(BlockState state) {
        return config.easyPlacementStatePatch && (isRailState(state) || isStairState(state)
                || state.hasProperty(BlockStateProperties.ATTACH_FACE));
    }

    private static boolean isRailState(BlockState state) {
        return state.hasProperty(BlockStateProperties.RAIL_SHAPE);
    }

    private static boolean isStairState(BlockState state) {
        return state.hasProperty(BlockStateProperties.STAIRS_SHAPE);
    }

    private static boolean hasV3PlacementProtocol() {
        return PlacementHandler.getEffectiveProtocolVersion() == EasyPlaceProtocol.V3;
    }

    private static Direction getAttachmentSupportDirection(BlockState state) {
        return switch (state.getValue(BlockStateProperties.ATTACH_FACE)) {
            case FLOOR -> Direction.DOWN;
            case CEILING -> Direction.UP;
            case WALL -> {
                Direction facing = getPlannedFacing(state);
                yield facing == null ? null : facing.getOpposite();
            }
        };
    }

    private static Direction getRailPlacementFacing(RailShape shape) {
        return switch (shape) {
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> Direction.EAST;
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH,
                    NORTH_EAST, NORTH_WEST, SOUTH_EAST, SOUTH_WEST -> Direction.NORTH;
        };
    }

    private static void sendLook(LocalPlayer player, float yaw, float pitch) {
        if (player.connection != null) {
            player.connection.send(new ServerboundMovePlayerPacket.Rot(yaw, pitch, player.onGround(), player.horizontalCollision));
        }
    }

    private static void selectHotbarSlot(Minecraft minecraft, int slot) {
        LocalPlayer player = minecraft.player;
        Inventory inventory = player.getInventory();
        if (inventory.getSelectedSlot() == slot) {
            return;
        }
        inventory.setSelectedSlot(slot);
        if (minecraft.getConnection() != null) {
            minecraft.getConnection().send(new ServerboundSetCarriedItemPacket(slot));
        }
    }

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
        if (!config.respectServerInteractionRange) {
            return true;
        }
        Vec3 eye = player.getEyePosition();
        double dx = Math.max(Math.max(pos.getX() - eye.x, eye.x - (pos.getX() + 1)), 0.0D);
        double dy = Math.max(Math.max(pos.getY() - eye.y, eye.y - (pos.getY() + 1)), 0.0D);
        double dz = Math.max(Math.max(pos.getZ() - eye.z, eye.z - (pos.getZ() + 1)), 0.0D);
        double range = player.blockInteractionRange() + INTERACTION_RANGE_TOLERANCE;
        return dx * dx + dy * dy + dz * dz < range * range;
    }

    private record PlaceMaterial(int slot) {
    }

    private record PlacementLook(float yaw, float pitch) {
    }

    private record PlacementCandidate(BlockPos pos, BlockState planned, PlaceMaterial material, BlockHitResult hit,
                                      double distanceSquared, double lookAlignment) {
    }
}
