package ses.csoh.easiereasyplace.config;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import ses.csoh.easiereasyplace.gui.BlockPickerScreen;
import ses.csoh.easiereasyplace.gui.EepMalilibConfigScreen;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.config.options.ConfigBoolean;
import fi.dy.masa.malilib.config.options.ConfigBooleanHotkeyed;
import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.config.options.ConfigInteger;
import fi.dy.masa.malilib.gui.GuiBase;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.List;

/** MaLiLib options and hotkeys, deliberately following the configuration style used by masa mods. */
public final class MalilibSettings {
    public static final ConfigHotkey OPEN_CONFIG_GUI = new ConfigHotkey("openConfigGui", "G,C", "").translatedName("easiereasyplace.config.hotkeys");
    public static final ConfigHotkey OPEN_CONFIG_F6 = new ConfigHotkey("openConfigF6", "F6", "").translatedName("easiereasyplace.config.hotkeys");
    public static final ConfigHotkey OPEN_BLOCK_WHITELIST = new ConfigHotkey("openBlockWhitelist", "", "").translatedName("easiereasyplace.config.hotkeys");
    public static final ConfigHotkey OPEN_FLUID_MATERIALS = new ConfigHotkey("openFluidMaterials", "", "").translatedName("easiereasyplace.config.hotkeys");

    public static final ConfigBooleanHotkeyed EASY_MINING_ENABLED = new ConfigBooleanHotkeyed("easyMiningEnabled", false, "", "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBooleanHotkeyed EASY_PLACEMENT_ENABLED = new ConfigBooleanHotkeyed("easyPlacementEnabled", false, "", "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBooleanHotkeyed FLUID_FILL_ENABLED = new ConfigBooleanHotkeyed("fluidFillEnabled", false, "", "").translatedName("easiereasyplace.config.generic");
    public static final ConfigInteger MINING_COOLDOWN = new ConfigInteger("easyMiningCooldown", 2, 0, 40, true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigInteger PLACEMENT_COOLDOWN = new ConfigInteger("easyPlacementCooldown", 2, 0, 40, true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean REMOVE_MISMATCHED = new ConfigBoolean("removeMismatchedBlocks", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean AUTO_SELECT_TOOL = new ConfigBoolean("autoSelectTool", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean AUTO_SELECT_PLACEMENT_BLOCK = new ConfigBoolean("autoSelectPlacementBlock", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean ROTATE_PLACEMENT_TO_MATCH_SCHEMATIC = new ConfigBoolean("rotatePlacementToMatchSchematic", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean USE_LITEMATICA_PLACEMENT_PROTOCOL = new ConfigBoolean("useLitematicaPlacementProtocol", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean EASY_PLACEMENT_STATE_PATCH = new ConfigBoolean("easyPlacementStatePatch", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean RESTORE_SELECTED_SLOT = new ConfigBoolean("restoreSelectedSlot", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean REQUIRE_ATTACK_HELD = new ConfigBoolean("requireAttackHeld", false, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean SKIP_BLOCK_ENTITIES = new ConfigBoolean("skipBlockEntities", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean DRAIN_WATER = new ConfigBoolean("drainWater", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean DRAIN_LAVA = new ConfigBoolean("drainLava", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean LAVA_SAFETY_ENABLED = new ConfigBoolean("lavaSafetyEnabled", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigInteger LAVA_SAFETY_RADIUS = new ConfigInteger("lavaSafetyRadius", 2, 0, 6, true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigInteger INTERACTION_RANGE_BLOCKS = new ConfigInteger("interactionRangeBlocks", 16, 1, 256, true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean RESPECT_SERVER_INTERACTION_RANGE = new ConfigBoolean("respectServerInteractionRange", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean SHOW_STATUS_MESSAGES = new ConfigBoolean("showStatusMessages", true, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean MINING_USE_VIEW_TARGET = new ConfigBoolean("miningUseViewTarget", false, "").translatedName("easiereasyplace.config.generic");
    public static final ConfigBoolean LOOK_DIRECTION_PRIORITY = new ConfigBoolean("lookDirectionPriority", false, "").translatedName("easiereasyplace.config.generic");

    public static final List<IConfigBase> PLACEMENT_OPTIONS = List.of(
            EASY_PLACEMENT_ENABLED,
            INTERACTION_RANGE_BLOCKS,
            RESPECT_SERVER_INTERACTION_RANGE,
            PLACEMENT_COOLDOWN,
            AUTO_SELECT_PLACEMENT_BLOCK,
            ROTATE_PLACEMENT_TO_MATCH_SCHEMATIC,
            USE_LITEMATICA_PLACEMENT_PROTOCOL,
            EASY_PLACEMENT_STATE_PATCH,
            LOOK_DIRECTION_PRIORITY,
            RESTORE_SELECTED_SLOT,
            SHOW_STATUS_MESSAGES);

    public static final List<IConfigBase> MINING_OPTIONS = List.of(
            EASY_MINING_ENABLED,
            INTERACTION_RANGE_BLOCKS,
            RESPECT_SERVER_INTERACTION_RANGE,
            MINING_COOLDOWN,
            REMOVE_MISMATCHED,
            AUTO_SELECT_TOOL,
            RESTORE_SELECTED_SLOT,
            REQUIRE_ATTACK_HELD,
            SKIP_BLOCK_ENTITIES,
            MINING_USE_VIEW_TARGET,
            SHOW_STATUS_MESSAGES);

    public static final List<IConfigBase> FLUID_OPTIONS = List.of(
            FLUID_FILL_ENABLED,
            DRAIN_WATER,
            DRAIN_LAVA,
            LAVA_SAFETY_ENABLED,
            LAVA_SAFETY_RADIUS,
            INTERACTION_RANGE_BLOCKS,
            RESPECT_SERVER_INTERACTION_RANGE,
            RESTORE_SELECTED_SLOT,
            SHOW_STATUS_MESSAGES);

    public static final List<IConfigBase> HOTKEY_OPTIONS = List.of(
            OPEN_CONFIG_GUI,
            OPEN_CONFIG_F6,
            OPEN_BLOCK_WHITELIST,
            OPEN_FLUID_MATERIALS,
            EASY_PLACEMENT_ENABLED,
            EASY_MINING_ENABLED,
            FLUID_FILL_ENABLED);

    public static final List<IConfigBase> OPTIONS = List.of(
            OPEN_CONFIG_GUI,
            OPEN_CONFIG_F6,
            OPEN_BLOCK_WHITELIST,
            OPEN_FLUID_MATERIALS,
            EASY_PLACEMENT_ENABLED,
            EASY_MINING_ENABLED,
            FLUID_FILL_ENABLED,
            INTERACTION_RANGE_BLOCKS,
            RESPECT_SERVER_INTERACTION_RANGE,
            PLACEMENT_COOLDOWN,
            MINING_COOLDOWN,
            AUTO_SELECT_PLACEMENT_BLOCK,
            ROTATE_PLACEMENT_TO_MATCH_SCHEMATIC,
            USE_LITEMATICA_PLACEMENT_PROTOCOL,
            EASY_PLACEMENT_STATE_PATCH,
            LOOK_DIRECTION_PRIORITY,
            REMOVE_MISMATCHED,
            AUTO_SELECT_TOOL,
            RESTORE_SELECTED_SLOT,
            REQUIRE_ATTACK_HELD,
            SKIP_BLOCK_ENTITIES,
            MINING_USE_VIEW_TARGET,
            DRAIN_WATER,
            DRAIN_LAVA,
            LAVA_SAFETY_ENABLED,
            LAVA_SAFETY_RADIUS,
            SHOW_STATUS_MESSAGES);

    private static final List<IHotkey> HOTKEYS = List.of(
            OPEN_CONFIG_GUI, OPEN_CONFIG_F6, OPEN_BLOCK_WHITELIST, OPEN_FLUID_MATERIALS,
            EASY_MINING_ENABLED, EASY_PLACEMENT_ENABLED, FLUID_FILL_ENABLED);

    /** Registers configurable hotkeys in MaLiLib's shared hotkey manager. */
    public static final IKeybindProvider KEYBIND_PROVIDER = new IKeybindProvider() {
        @Override
        public void addKeysToMap(IKeybindManager manager) {
            for (IHotkey hotkey : HOTKEYS) {
                manager.addKeybindToMap(hotkey.getKeybind());
            }
        }

        @Override
        public void addHotkeys(IKeybindManager manager) {
            manager.addHotkeysForCategory(EasierEasyPlaceClient.MOD_ID, "easiereasyplace.hotkeys.category", HOTKEYS);
        }
    };

    private MalilibSettings() {
    }

    public static void initialize() {
        loadFromPersistentConfig();
        OPEN_CONFIG_GUI.getKeybind().setCallback((action, keybind) -> openConfig(action));
        OPEN_CONFIG_F6.getKeybind().setCallback((action, keybind) -> openConfig(action));
        OPEN_BLOCK_WHITELIST.getKeybind().setCallback((action, keybind) -> openPicker(action, BlockPickerScreen.PickerMode.WHITELIST));
        OPEN_FLUID_MATERIALS.getKeybind().setCallback((action, keybind) -> openPicker(action, BlockPickerScreen.PickerMode.FLUID_MATERIALS));
        EASY_MINING_ENABLED.getKeybind().setCallback((action, keybind) -> toggleEasyMining(action));
        EASY_PLACEMENT_ENABLED.getKeybind().setCallback((action, keybind) -> toggleEasyPlacement(action));
        FLUID_FILL_ENABLED.getKeybind().setCallback((action, keybind) -> toggleFluidFill(action));
    }

    private static boolean openConfig(KeyAction action) {
        if (action != KeyAction.PRESS) {
            return false;
        }
        GuiBase.openGui(new EepMalilibConfigScreen());
        return true;
    }

    private static boolean openPicker(KeyAction action, BlockPickerScreen.PickerMode mode) {
        if (action != KeyAction.PRESS) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.setScreen(new BlockPickerScreen(minecraft.screen, mode));
        return true;
    }

    private static boolean toggleEasyMining(KeyAction action) {
        if (action != KeyAction.PRESS) {
            return false;
        }
        EASY_MINING_ENABLED.toggleBooleanValue();
        saveToPersistentConfig();
        showToggleMessage("easiereasyplace.config.generic.name.easyMiningEnabled", EASY_MINING_ENABLED.getBooleanValue());
        return true;
    }

    private static boolean toggleFluidFill(KeyAction action) {
        if (action != KeyAction.PRESS) {
            return false;
        }
        FLUID_FILL_ENABLED.toggleBooleanValue();
        saveToPersistentConfig();
        showToggleMessage("easiereasyplace.config.generic.name.fluidFillEnabled", FLUID_FILL_ENABLED.getBooleanValue());
        return true;
    }

    private static boolean toggleEasyPlacement(KeyAction action) {
        if (action != KeyAction.PRESS) {
            return false;
        }
        EASY_PLACEMENT_ENABLED.toggleBooleanValue();
        saveToPersistentConfig();
        showToggleMessage("easiereasyplace.config.generic.name.easyPlacementEnabled", EASY_PLACEMENT_ENABLED.getBooleanValue());
        return true;
    }

    private static void showToggleMessage(String featureKey, boolean enabled) {
        Minecraft minecraft = Minecraft.getInstance();
        if (SHOW_STATUS_MESSAGES.getBooleanValue() && minecraft.player != null) {
            Component state = Component.translatable(enabled
                            ? "easiereasyplace.message.state.on"
                            : "easiereasyplace.message.state.off")
                    .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.RED);
            minecraft.player.displayClientMessage(
                    Component.translatable("easiereasyplace.message.toggle", Component.translatable(featureKey), state), true);
        }
    }

    public static void loadFromPersistentConfig() {
        EepConfig config = EasierEasyPlaceClient.CONFIG;
        EASY_MINING_ENABLED.setBooleanValue(config.easyMiningEnabled);
        EASY_PLACEMENT_ENABLED.setBooleanValue(config.easyPlacementEnabled);
        FLUID_FILL_ENABLED.setBooleanValue(config.fluidFillEnabled);
        MINING_COOLDOWN.setIntegerValue(config.miningCooldownTicks);
        PLACEMENT_COOLDOWN.setIntegerValue(config.placementCooldownTicks);
        REMOVE_MISMATCHED.setBooleanValue(config.removeMismatchedBlocks);
        AUTO_SELECT_TOOL.setBooleanValue(config.autoSelectTool);
        AUTO_SELECT_PLACEMENT_BLOCK.setBooleanValue(config.autoSelectPlacementBlock);
        ROTATE_PLACEMENT_TO_MATCH_SCHEMATIC.setBooleanValue(config.rotatePlacementToMatchSchematic);
        USE_LITEMATICA_PLACEMENT_PROTOCOL.setBooleanValue(config.useLitematicaPlacementProtocol);
        EASY_PLACEMENT_STATE_PATCH.setBooleanValue(config.easyPlacementStatePatch);
        RESTORE_SELECTED_SLOT.setBooleanValue(config.restoreSelectedSlot);
        REQUIRE_ATTACK_HELD.setBooleanValue(config.requireAttackHeld);
        SKIP_BLOCK_ENTITIES.setBooleanValue(config.skipBlockEntities);
        DRAIN_WATER.setBooleanValue(config.drainWater);
        DRAIN_LAVA.setBooleanValue(config.drainLava);
        LAVA_SAFETY_ENABLED.setBooleanValue(config.lavaSafetyEnabled);
        LAVA_SAFETY_RADIUS.setIntegerValue(config.lavaSafetyRadius);
        INTERACTION_RANGE_BLOCKS.setIntegerValue((int) Math.round(config.interactionRange));
        RESPECT_SERVER_INTERACTION_RANGE.setBooleanValue(config.respectServerInteractionRange);
        MINING_USE_VIEW_TARGET.setBooleanValue(config.miningUseViewTarget);
        SHOW_STATUS_MESSAGES.setBooleanValue(config.showStatusMessages);
        LOOK_DIRECTION_PRIORITY.setBooleanValue(config.targetPriority == EepConfig.TargetPriority.LOOK_DIRECTION);
        OPEN_CONFIG_GUI.getKeybind().setValueFromString(config.openConfigHotkey);
        OPEN_CONFIG_F6.getKeybind().setValueFromString(config.openConfigF6Hotkey);
        OPEN_BLOCK_WHITELIST.getKeybind().setValueFromString(config.openBlockWhitelistHotkey);
        OPEN_FLUID_MATERIALS.getKeybind().setValueFromString(config.openFluidMaterialsHotkey);
        EASY_MINING_ENABLED.getKeybind().setValueFromString(config.easyMiningHotkey);
        EASY_PLACEMENT_ENABLED.getKeybind().setValueFromString(config.easyPlacementHotkey);
        FLUID_FILL_ENABLED.getKeybind().setValueFromString(config.fluidFillHotkey);
    }

    public static void saveToPersistentConfig() {
        EepConfig config = EasierEasyPlaceClient.CONFIG;
        config.easyMiningEnabled = EASY_MINING_ENABLED.getBooleanValue();
        config.easyPlacementEnabled = EASY_PLACEMENT_ENABLED.getBooleanValue();
        config.fluidFillEnabled = FLUID_FILL_ENABLED.getBooleanValue();
        config.miningCooldownTicks = MINING_COOLDOWN.getIntegerValue();
        config.placementCooldownTicks = PLACEMENT_COOLDOWN.getIntegerValue();
        config.removeMismatchedBlocks = REMOVE_MISMATCHED.getBooleanValue();
        config.autoSelectTool = AUTO_SELECT_TOOL.getBooleanValue();
        config.autoSelectPlacementBlock = AUTO_SELECT_PLACEMENT_BLOCK.getBooleanValue();
        config.rotatePlacementToMatchSchematic = ROTATE_PLACEMENT_TO_MATCH_SCHEMATIC.getBooleanValue();
        config.useLitematicaPlacementProtocol = USE_LITEMATICA_PLACEMENT_PROTOCOL.getBooleanValue();
        config.easyPlacementStatePatch = EASY_PLACEMENT_STATE_PATCH.getBooleanValue();
        config.restoreSelectedSlot = RESTORE_SELECTED_SLOT.getBooleanValue();
        config.requireAttackHeld = REQUIRE_ATTACK_HELD.getBooleanValue();
        config.skipBlockEntities = SKIP_BLOCK_ENTITIES.getBooleanValue();
        config.drainWater = DRAIN_WATER.getBooleanValue();
        config.drainLava = DRAIN_LAVA.getBooleanValue();
        config.lavaSafetyEnabled = LAVA_SAFETY_ENABLED.getBooleanValue();
        config.lavaSafetyRadius = LAVA_SAFETY_RADIUS.getIntegerValue();
        config.interactionRange = INTERACTION_RANGE_BLOCKS.getIntegerValue();
        config.respectServerInteractionRange = RESPECT_SERVER_INTERACTION_RANGE.getBooleanValue();
        config.miningUseViewTarget = MINING_USE_VIEW_TARGET.getBooleanValue();
        config.showStatusMessages = SHOW_STATUS_MESSAGES.getBooleanValue();
        config.targetPriority = LOOK_DIRECTION_PRIORITY.getBooleanValue()
                ? EepConfig.TargetPriority.LOOK_DIRECTION
                : EepConfig.TargetPriority.NEAREST;
        config.openConfigHotkey = OPEN_CONFIG_GUI.getKeybind().getStringValue();
        config.openConfigF6Hotkey = OPEN_CONFIG_F6.getKeybind().getStringValue();
        config.openBlockWhitelistHotkey = OPEN_BLOCK_WHITELIST.getKeybind().getStringValue();
        config.openFluidMaterialsHotkey = OPEN_FLUID_MATERIALS.getKeybind().getStringValue();
        config.easyMiningHotkey = EASY_MINING_ENABLED.getKeybind().getStringValue();
        config.easyPlacementHotkey = EASY_PLACEMENT_ENABLED.getKeybind().getStringValue();
        config.fluidFillHotkey = FLUID_FILL_ENABLED.getKeybind().getStringValue();
        config.save();
    }
}
