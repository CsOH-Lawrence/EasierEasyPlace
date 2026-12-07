package ses.csoh.easiereasyplace.placement;

import ses.csoh.easiereasyplace.config.EepConfig;
import ses.csoh.easiereasyplace.util.PlacementQueryHelper;
import fi.dy.masa.litematica.util.EasyPlaceProtocol;
import fi.dy.masa.litematica.util.PlacementHandler;
import fi.dy.masa.litematica.util.EasyPlaceUtils;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.malilib.util.position.IntBoundingBox;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CartographyTableBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LoomBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SmithingTableBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBannerBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallSkullBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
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
    private static final int HINT_COOLDOWN_TICKS = 40;

    private final EepConfig config;
    private int cooldown;
    private int hintCooldown;

    public EasyPlacementController(EepConfig config) {
        this.config = config;
    }

    /** Handles one right-click when a valid projected placement can be found. */
    public boolean tryStart(Minecraft minecraft) {
        if (!config.easyPlacementEnabled || minecraft.gui.screen() != null
                || minecraft.hitResult instanceof EntityHitResult || !canUse(minecraft)) {
            return false;
        }
        if (cooldown > 0) {
            // Holding right-click triggers startUseItem() every tick once our mixin cancels the
            // vanilla rightClickDelay. Consume the click while cooling down so it never leaks to
            // vanilla and places a stray block or opens a container at the crosshair.
            return true;
        }

        SearchOutcome outcome = findPlacement(minecraft);
        if (outcome.candidate() != null) {
            return place(minecraft, outcome.candidate());
        }
        maybeShowHint(minecraft.player, outcome);
        return false;
    }

    public void tick() {
        if (cooldown > 0) {
            cooldown--;
        }
        if (hintCooldown > 0) {
            hintCooldown--;
        }
    }

    public void reset() {
        cooldown = 0;
        hintCooldown = 0;
    }

    private boolean canUse(Minecraft minecraft) {
        return minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null
                && SchematicWorldHandler.getSchematicWorld() != null
                && PlacementQueryHelper.hasEnabledPlacement();
    }

    private SearchOutcome findPlacement(Minecraft minecraft) {
        Level schematicWorld = SchematicWorldHandler.getSchematicWorld();
        Level realWorld = minecraft.level;
        LocalPlayer player = minecraft.player;
        BlockPos center = player.blockPosition();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        double searchRange = getEffectiveSearchRange(player);
        double maxDistanceSquared = searchRange * searchRange;
        int radius = (int) Math.ceil(searchRange);
        int worldMinY = realWorld.getMinY();
        int worldMaxY = realWorld.getMaxY();
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Map<Block, Optional<PlaceMaterial>> materials = new HashMap<>();

        PlacementCandidate best = null;
        boolean sawMissingMaterial = false;
        boolean sawRailNeedsV3 = false;

        for (IntBoundingBox box : PlacementQueryHelper.getRelevantPlacementBoxes(center, radius)) {
            int minX = Math.max(box.minX(), center.getX() - radius);
            int minY = Math.max(Math.max(box.minY(), center.getY() - radius), worldMinY);
            int minZ = Math.max(box.minZ(), center.getZ() - radius);
            int maxX = Math.min(box.maxX(), center.getX() + radius);
            int maxY = Math.min(Math.min(box.maxY(), center.getY() + radius), worldMaxY);
            int maxZ = Math.min(box.maxZ(), center.getZ() + radius);

            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        pos.set(x, y, z);
                        Vec3 targetCenter = Vec3.atCenterOf(pos);
                        double distanceSquared = eye.distanceToSqr(targetCenter);
                        if (distanceSquared > maxDistanceSquared || !isWithinActionRange(player, pos)) {
                            continue;
                        }

                        BlockState planned = schematicWorld.getBlockState(pos);
                        BlockState actual = realWorld.getBlockState(pos);
                        boolean completingDoubleSlab = isCompletableDoubleSlab(planned, actual);
                        // Do not overwrite a normal block (except completing a matching single slab
                        // into a double slab). Removing mismatches remains the job of easy mining.
                        if (planned.isAir() || planned.equals(actual)
                                || (!completingDoubleSlab && !actual.isAir() && actual.getFluidState().isEmpty())) {
                            continue;
                        }
                        // Vanilla recalculates rail connections from neighbouring rails. Only the V3
                        // protocol encodes exact rail shape, so skipping avoids wrong rail layouts.
                        if (shouldUseStatePatch(planned) && isRailState(planned) && !hasV3PlacementProtocol()) {
                            sawRailNeedsV3 = true;
                            continue;
                        }

                        Optional<PlaceMaterial> material = materials.computeIfAbsent(planned.getBlock(),
                                block -> findMaterial(player, block));
                        if (material.isEmpty()) {
                            sawMissingMaterial = true;
                            continue;
                        }

                        Optional<BlockHitResult> hit = completingDoubleSlab
                                ? createDoubleSlabHit(pos, planned, actual)
                                : findPlacementHit(realWorld, schematicWorld, pos, planned, player);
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
        }
        return new SearchOutcome(best, sawMissingMaterial, sawRailNeedsV3);
    }

    private void maybeShowHint(LocalPlayer player, SearchOutcome outcome) {
        if (!config.showStatusMessages || hintCooldown > 0 || player == null) {
            return;
        }
        if (outcome.sawMissingMaterial()) {
            player.sendOverlayMessage(Component.translatable("easiereasyplace.message.placement.missingMaterial")
                    .withStyle(ChatFormatting.YELLOW));
            hintCooldown = HINT_COOLDOWN_TICKS;
        } else if (outcome.sawRailNeedsV3()) {
            player.sendOverlayMessage(Component.translatable("easiereasyplace.message.placement.railNeedsV3")
                    .withStyle(ChatFormatting.YELLOW));
            hintCooldown = HINT_COOLDOWN_TICKS;
        }
    }

    private static boolean isCompletableDoubleSlab(BlockState planned, BlockState actual) {
        return planned.hasProperty(BlockStateProperties.SLAB_TYPE)
                && planned.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE
                && actual.is(planned.getBlock())
                && actual.hasProperty(BlockStateProperties.SLAB_TYPE)
                && actual.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.DOUBLE;
    }

    private Optional<BlockHitResult> createDoubleSlabHit(BlockPos pos, BlockState planned, BlockState actual) {
        SlabType currentType = actual.getValue(BlockStateProperties.SLAB_TYPE);
        Direction face = currentType == SlabType.BOTTOM ? Direction.UP : Direction.DOWN;
        Vec3 hitPos = new Vec3(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D);
        return Optional.of(new BlockHitResult(
                applyPlacementProtocol(pos, planned, hitPos, shouldUseStatePatch(planned)),
                face, pos.immutable(), false));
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
        if (requiredBlock instanceof FlowerPotBlock && requiredBlock != net.minecraft.world.level.block.Blocks.FLOWER_POT) {
            return Optional.empty();
        }
        Item requiredItem = requiredBlock.asItem();
        if (requiredItem == Items.AIR) {
            return Optional.empty();
        }

        Inventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        ItemStack selectedStack = inventory.getItem(selected);
        if (!selectedStack.isEmpty() && matchesMaterial(selectedStack, requiredBlock, requiredItem)) {
            return Optional.of(new PlaceMaterial(selected));
        }
        if (!config.autoSelectPlacementBlock) {
            return Optional.empty();
        }

        for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
            if (slot == selected) {
                continue;
            }
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && matchesMaterial(stack, requiredBlock, requiredItem)) {
                return Optional.of(new PlaceMaterial(slot));
            }
        }
        return Optional.empty();
    }

    private static boolean matchesMaterial(ItemStack stack, Block requiredBlock, Item requiredItem) {
        return Block.byItem(stack.getItem()) == requiredBlock
                || (isWallVariantBlock(requiredBlock) && stack.getItem() == requiredItem);
    }

    private static boolean isWallVariantBlock(Block block) {
        return block instanceof WallTorchBlock
                || block instanceof WallSignBlock
                || block instanceof WallHangingSignBlock
                || block instanceof WallBannerBlock
                || block instanceof WallSkullBlock;
    }

    private Optional<BlockHitResult> findPlacementHit(Level realWorld, Level schematicWorld, BlockPos target,
                                                        BlockState planned, LocalPlayer player) {
        if (shouldUseStatePatch(planned)) {
            return findStatePatchedHit(realWorld, schematicWorld, target, planned, player);
        }

        if (planned.hasProperty(BlockStateProperties.FACING_HOPPER)) {
            Direction hopperFacing = planned.getValue(BlockStateProperties.FACING_HOPPER);
            if (hopperFacing == Direction.DOWN) {
                Optional<BlockHitResult> down = trySupport(realWorld, schematicWorld, target, planned, player,
                        Direction.DOWN, false, false);
                if (down.isPresent()) {
                    return down;
                }
                return trySupport(realWorld, schematicWorld, target, planned, player, Direction.UP, false, false);
            }
            return trySupport(realWorld, schematicWorld, target, planned, player, hopperFacing, false, false);
        }

        if (planned.hasProperty(BlockStateProperties.AXIS)) {
            Direction.Axis axis = planned.getValue(BlockStateProperties.AXIS);
            for (Direction dir : directionsForAxis(axis)) {
                Optional<BlockHitResult> axisHit = trySupport(realWorld, schematicWorld, target, planned, player,
                        dir, false, false);
                if (axisHit.isPresent()) {
                    return axisHit;
                }
            }
        }

        Direction facing = getPlannedFacing(planned);
        if (isWallVariantBlock(planned.getBlock()) && facing != null) {
            return trySupport(realWorld, schematicWorld, target, planned, player, facing.getOpposite(), false, true);
        }

        boolean requireSturdy = requiresSturdySupport(planned);
        for (int pass = 0; pass < (requireSturdy ? 1 : 2); pass++) {
            boolean sturdyOnly = (pass == 0);
            if (facing != null) {
                Optional<BlockHitResult> preferred = trySupport(realWorld, schematicWorld, target, planned, player,
                        facing.getOpposite(), false, sturdyOnly);
                if (preferred.isPresent()) {
                    return preferred;
                }
            }
            for (Direction direction : Direction.values()) {
                if (direction == (facing == null ? null : facing.getOpposite())) {
                    continue;
                }
                Optional<BlockHitResult> hit = trySupport(realWorld, schematicWorld, target, planned, player,
                        direction, false, sturdyOnly);
                if (hit.isPresent()) {
                    return hit;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<BlockHitResult> findStatePatchedHit(Level realWorld, Level schematicWorld, BlockPos target,
                                                           BlockState planned, LocalPlayer player) {
        if (isRailState(planned)) {
            // Rails require a sturdy block below them. Clicking a horizontal neighbour can make vanilla join tracks.
            return trySupport(realWorld, schematicWorld, target, planned, player, Direction.DOWN, true, true);
        }

        if (planned.hasProperty(BlockStateProperties.ATTACH_FACE)) {
            Direction supportDirection = getAttachmentSupportDirection(planned);
            return supportDirection == null
                    ? Optional.empty()
                    : trySupport(realWorld, schematicWorld, target, planned, player, supportDirection, true, true);
        }

        if (isSlabState(planned)) {
            SlabType slabType = planned.getValue(BlockStateProperties.SLAB_TYPE);
            if (slabType == SlabType.BOTTOM) {
                Optional<BlockHitResult> floor = trySupport(realWorld, schematicWorld, target, planned, player,
                        Direction.DOWN, true, false);
                if (floor.isPresent()) {
                    return floor;
                }
            } else if (slabType == SlabType.TOP) {
                Optional<BlockHitResult> ceiling = trySupport(realWorld, schematicWorld, target, planned, player,
                        Direction.UP, true, false);
                if (ceiling.isPresent()) {
                    return ceiling;
                }
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                Optional<BlockHitResult> sideHit = trySupport(realWorld, schematicWorld, target, planned, player,
                        direction, true, false);
                if (sideHit.isPresent()) {
                    return sideHit;
                }
            }
            if (slabType == SlabType.DOUBLE) {
                Optional<BlockHitResult> floor = trySupport(realWorld, schematicWorld, target, planned, player,
                        Direction.DOWN, true, false);
                if (floor.isPresent()) {
                    return floor;
                }
                return trySupport(realWorld, schematicWorld, target, planned, player, Direction.UP, true, false);
            }
            return Optional.empty();
        }

        if (isStairState(planned) || isTrapDoorState(planned)) {
            Half desiredHalf = planned.getValue(BlockStateProperties.HALF);
            Direction facing = getPlannedFacing(planned);
            if (isTrapDoorState(planned)) {
                // Trapdoors placed on a horizontal side inherit FACING from the clicked face (not player yaw).
                if (facing != null && facing.getAxis().isHorizontal()) {
                    Optional<BlockHitResult> wallHit = trySupport(realWorld, schematicWorld, target, planned, player,
                            facing.getOpposite(), true, false);
                    if (wallHit.isPresent()) {
                        return wallHit;
                    }
                }
                Direction verticalSupport = desiredHalf == Half.TOP ? Direction.UP : Direction.DOWN;
                return trySupport(realWorld, schematicWorld, target, planned, player, verticalSupport, true, false);
            }

            // Stairs: horizontal side hits set Half from hit Y, while UP/DOWN hits force TOP/BOTTOM.
            Direction preferredDirection = facing != null && facing.getAxis().isHorizontal()
                    ? facing.getOpposite()
                    : null;
            if (preferredDirection != null) {
                Optional<BlockHitResult> preferred = trySupport(realWorld, schematicWorld, target, planned, player,
                        preferredDirection, true, false);
                if (preferred.isPresent()) {
                    return preferred;
                }
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (direction == preferredDirection) {
                    continue;
                }
                Optional<BlockHitResult> sideHit = trySupport(realWorld, schematicWorld, target, planned, player,
                        direction, true, false);
                if (sideHit.isPresent()) {
                    return sideHit;
                }
            }
            Direction verticalSupport = desiredHalf == Half.TOP ? Direction.UP : Direction.DOWN;
            return trySupport(realWorld, schematicWorld, target, planned, player, verticalSupport, true, false);
        }

        return Optional.empty();
    }

    private Optional<BlockHitResult> trySupport(Level realWorld, Level schematicWorld, BlockPos target,
                                                 BlockState planned, LocalPlayer player, Direction offsetFromTarget,
                                                 boolean statePatch, boolean sturdyOnly) {
        BlockPos support = target.relative(offsetFromTarget);
        BlockState actualSupport = realWorld.getBlockState(support);
        Direction face = offsetFromTarget.getOpposite();
        if (actualSupport.isAir() || !actualSupport.getFluidState().isEmpty() || actualSupport.canBeReplaced()
                || actualSupport.getShape(realWorld, support).isEmpty()) {
            return Optional.empty();
        }
        // Inside an enabled placement, only build off already-correct schematic blocks so we do not
        // click temporary mismatched blocks slated for mining. Outside placements (e.g. world
        // ground underneath layer 0), allow existing solid terrain as valid support.
        if (PlacementQueryHelper.isInsideEnabledPlacement(support)) {
            BlockState plannedSupport = schematicWorld.getBlockState(support);
            if (plannedSupport.isAir() || !plannedSupport.equals(actualSupport)) {
                return Optional.empty();
            }
        }
        if (sturdyOnly && !actualSupport.isFaceSturdy(realWorld, support, face)) {
            return Optional.empty();
        }
        // Avoid accidentally opening containers, crafting tables, doors or flipping switches unless sneaking.
        if (!player.isShiftKeyDown() && isInteractableSupport(actualSupport)) {
            return Optional.empty();
        }
        if (!isWithinActionRange(player, target) || !isWithinActionRange(player, support)) {
            return Optional.empty();
        }

        Vec3 hitPosition = getHitPosition(support, face, planned, statePatch);
        return Optional.of(new BlockHitResult(applyPlacementProtocol(target, planned, hitPosition, statePatch),
                face, support, false));
    }

    private static boolean isInteractableSupport(BlockState state) {
        if (state.hasBlockEntity()) {
            return true;
        }
        Block block = state.getBlock();
        return block instanceof CraftingTableBlock
                || block instanceof DoorBlock
                || block instanceof TrapDoorBlock
                || block instanceof FenceGateBlock
                || block instanceof ButtonBlock
                || block instanceof LeverBlock
                || block instanceof AnvilBlock
                || block instanceof NoteBlock
                || block instanceof DiodeBlock
                || block instanceof BedBlock
                || block instanceof EnchantingTableBlock
                || block instanceof LoomBlock
                || block instanceof StonecutterBlock
                || block instanceof GrindstoneBlock
                || block instanceof CartographyTableBlock
                || block instanceof SmithingTableBlock
                || block instanceof BellBlock;
    }

    private static boolean requiresSturdySupport(BlockState planned) {
        return isRailState(planned)
                || planned.hasProperty(BlockStateProperties.ATTACH_FACE)
                || isWallVariantBlock(planned.getBlock());
    }

    private static Direction[] directionsForAxis(Direction.Axis axis) {
        return switch (axis) {
            case X -> new Direction[]{Direction.WEST, Direction.EAST};
            case Y -> new Direction[]{Direction.DOWN, Direction.UP};
            case Z -> new Direction[]{Direction.NORTH, Direction.SOUTH};
        };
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
        if (statePatch && face.getAxis().isHorizontal()) {
            if (planned.hasProperty(BlockStateProperties.HALF)) {
                y = support.getY() + (planned.getValue(BlockStateProperties.HALF) == Half.TOP ? 0.75D : 0.25D);
            } else if (planned.hasProperty(BlockStateProperties.SLAB_TYPE)) {
                SlabType type = planned.getValue(BlockStateProperties.SLAB_TYPE);
                if (type == SlabType.TOP) {
                    y = support.getY() + 0.75D;
                } else if (type == SlabType.BOTTOM) {
                    y = support.getY() + 0.25D;
                }
            }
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

        player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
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

    /**
     * Computes the server-side rotation required so vanilla getStateForPlacement() produces the
     * planned facing without moving the player's local camera.
     */
    private static PlacementLook getPlacementLook(LocalPlayer player, BlockState state, boolean statePatch) {
        Direction desiredFacing = getPlannedFacing(state);
        boolean sameAsPlayerLook = usesSameDirectionAsLook(state);
        if (desiredFacing == null && statePatch && isRailState(state)) {
            desiredFacing = getRailPlacementFacing(state.getValue(BlockStateProperties.RAIL_SHAPE));
            sameAsPlayerLook = true;
        }
        if (desiredFacing == null) {
            return null;
        }
        Direction lookDirection = sameAsPlayerLook ? desiredFacing : desiredFacing.getOpposite();
        return switch (lookDirection) {
            case UP -> new PlacementLook(player.getYRot(), -90.0F);
            case DOWN -> new PlacementLook(player.getYRot(), 90.0F);
            // Force level pitch (0.0F) for horizontal facings so 6-way blocks (pistons, observers,
            // dispensers) never accidentally face UP/DOWN when the player is looking steeply up/down.
            default -> new PlacementLook(lookDirection.toYRot(), 0.0F);
        };
    }

    /**
     * Vanilla blocks whose getStateForPlacement sets FACING directly to player's look direction
     * (without .getOpposite()).
     */
    private static boolean usesSameDirectionAsLook(BlockState state) {
        Block block = state.getBlock();
        return block instanceof ObserverBlock
                || block instanceof StairBlock
                || block instanceof DoorBlock
                || block instanceof FenceGateBlock
                || block instanceof BedBlock
                || block instanceof BaseRailBlock;
    }

    private boolean shouldUseStatePatch(BlockState state) {
        return config.easyPlacementStatePatch && (isRailState(state) || isStairState(state)
                || isSlabState(state) || isTrapDoorState(state)
                || state.hasProperty(BlockStateProperties.ATTACH_FACE));
    }

    private static boolean isRailState(BlockState state) {
        return state.hasProperty(BlockStateProperties.RAIL_SHAPE);
    }

    private static boolean isStairState(BlockState state) {
        return state.hasProperty(BlockStateProperties.STAIRS_SHAPE);
    }

    private static boolean isSlabState(BlockState state) {
        return state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getBlock() instanceof SlabBlock;
    }

    private static boolean isTrapDoorState(BlockState state) {
        return state.getBlock() instanceof TrapDoorBlock && state.hasProperty(BlockStateProperties.HALF);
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
        return Math.min(config.interactionRange, player.blockInteractionRange());
    }

    private boolean isWithinActionRange(Player player, BlockPos pos) {
        if (player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > config.interactionRange * config.interactionRange) {
            return false;
        }
        if (!config.respectServerInteractionRange) {
            return true;
        }
        return player.isWithinBlockInteractionRange(pos, 0.0D);
    }

    private record PlaceMaterial(int slot) {
    }

    private record PlacementLook(float yaw, float pitch) {
    }

    private record PlacementCandidate(BlockPos pos, BlockState planned, PlaceMaterial material, BlockHitResult hit,
                                      double distanceSquared, double lookAlignment) {
    }

    private record SearchOutcome(PlacementCandidate candidate, boolean sawMissingMaterial, boolean sawRailNeedsV3) {
    }
}
