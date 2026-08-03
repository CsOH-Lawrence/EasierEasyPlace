package ses.csoh.easiereasyplace.config;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.resources.ResourceLocation;

public final class EepConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir()
            .resolve(EasierEasyPlaceClient.MOD_ID + ".json");

    /** Incremented only for user-facing configuration migrations. */
    public int configVersion = 9;
    public boolean easyMiningEnabled = false;
    public boolean easyPlacementEnabled = false;
    public int miningCooldownTicks = 2;
    public int placementCooldownTicks = 2;
    public boolean removeMismatchedBlocks = true;
    public boolean autoSelectTool = true;
    public boolean autoSelectPlacementBlock = true;
    public boolean rotatePlacementToMatchSchematic = true;
    public boolean useLitematicaPlacementProtocol = true;
    /** Use state-aware hit positions and V3 protocol data for rails, stairs and attached blocks. */
    public boolean easyPlacementStatePatch = true;
    public boolean restoreSelectedSlot = true;
    public boolean requireAttackHeld = true;
    public boolean skipBlockEntities = true;
    public boolean showStatusMessages = true;
    public List<String> protectedBlockIds = defaultProtectedBlockIds();
    public boolean fluidFillEnabled = false;
    public boolean drainWater = true;
    public boolean drainLava = true;
    /** Client-side maximum range used to search projection targets, in blocks. */
    public double interactionRange = 16.0D;
    /** When enabled, use the live block interaction range attribute sent by the server as a hard cap. */
    public boolean respectServerInteractionRange = false;
    public List<String> fluidFillBlockIds = new ArrayList<>(List.of(
            "minecraft:sand", "minecraft:red_sand", "minecraft:gravel", "minecraft:dirt", "minecraft:cobblestone"));
    public TargetPriority targetPriority = TargetPriority.NEAREST;
    /** Stored separately because MaLiLib's hotkey editor owns the user-facing representation. */
    public String openConfigHotkey = "G,C";
    public String openConfigF6Hotkey = "F6";
    public String easyMiningHotkey = "";
    public String easyPlacementHotkey = "";
    public String fluidFillHotkey = "";
    public String openBlockWhitelistHotkey = "";
    public String openFluidMaterialsHotkey = "";

    public enum TargetPriority {
        NEAREST,
        LOOK_DIRECTION
    }

    public static EepConfig load() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                EepConfig parsed = GSON.fromJson(Files.readString(CONFIG_PATH), EepConfig.class);
                if (parsed != null) {
                    parsed.sanitize();
                    return parsed;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // The default configuration is safe and will replace a malformed file on the next save.
        }

        return new EepConfig();
    }

    public void save() {
        sanitize();
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(this));
        } catch (IOException ignored) {
            // A missing or read-only config directory must not prevent a client from joining a world.
        }
    }

    private void sanitize() {
        if (configVersion < 2 && "E,C".equals(openConfigHotkey)) {
            // Version 0.1.0 used E+C, which also triggers the inventory key.
            openConfigHotkey = "B,C";
        }
        if (configVersion < 3 && "B,C".equals(openConfigHotkey)) {
            // JourneyMap commonly reserves B; G+C was chosen by the user for the next default.
            openConfigHotkey = "G,C";
        }
        configVersion = 9;
        interactionRange = clamp(interactionRange, 1.0D, 256.0D);
        miningCooldownTicks = clamp(miningCooldownTicks, 0, 40);
        placementCooldownTicks = clamp(placementCooldownTicks, 0, 40);
        if (targetPriority == null) {
            targetPriority = TargetPriority.NEAREST;
        }
        if (openConfigHotkey == null) {
            openConfigHotkey = "G,C";
        }
        if (openConfigF6Hotkey == null) {
            openConfigF6Hotkey = "F6";
        }
        if (easyMiningHotkey == null) {
            easyMiningHotkey = "";
        }
        if (easyPlacementHotkey == null) {
            easyPlacementHotkey = "";
        }
        if (fluidFillHotkey == null) {
            fluidFillHotkey = "";
        }
        if (openBlockWhitelistHotkey == null) {
            openBlockWhitelistHotkey = "";
        }
        if (openFluidMaterialsHotkey == null) {
            openFluidMaterialsHotkey = "";
        }
        protectedBlockIds = sanitizeBlockIds(protectedBlockIds, 512);
        fluidFillBlockIds = sanitizeBlockIds(fluidFillBlockIds, 5);
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static List<String> defaultProtectedBlockIds() {
        List<String> ids = new ArrayList<>(List.of(
                "minecraft:barrel", "minecraft:chest", "minecraft:trapped_chest", "minecraft:ender_chest",
                "minecraft:hopper", "minecraft:dispenser", "minecraft:dropper", "minecraft:furnace",
                "minecraft:blast_furnace", "minecraft:smoker", "minecraft:brewing_stand", "minecraft:crafter",
                "minecraft:chiseled_bookshelf", "minecraft:decorated_pot", "minecraft:lectern", "minecraft:beehive",
                "minecraft:bee_nest", "minecraft:campfire", "minecraft:soul_campfire"));
        for (String color : List.of("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
                "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black")) {
            ids.add("minecraft:" + color + "_shulker_box");
        }
        ids.add("minecraft:shulker_box");
        return ids;
    }

    private static List<String> sanitizeBlockIds(List<String> ids, int maximum) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && ResourceLocation.tryParse(id) != null) {
                    result.add(id);
                    if (result.size() == maximum) {
                        break;
                    }
                }
            }
        }
        return new ArrayList<>(result);
    }
}

