package ses.csoh.easiereasyplace.util;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.malilib.util.position.IntBoundingBox;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Shared Litematica placement-part spatial queries so both placement and mining avoid O(range^3)
 * scans of empty world space at large work ranges.
 */
public final class PlacementQueryHelper {
    private PlacementQueryHelper() {
    }

    public static List<IntBoundingBox> getRelevantPlacementBoxes(BlockPos center, int radius) {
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

    public static boolean isInsideEnabledPlacement(BlockPos pos) {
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
                        && part.getBox().contains(pos));
    }

    public static boolean hasEnabledPlacement() {
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        return manager != null && manager.getAllSchematicsPlacements().stream()
                .anyMatch(placement -> placement.isEnabled()
                        && !placement.getEnabledRelativeSubRegionPlacements().isEmpty());
    }
}
