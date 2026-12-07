package ses.csoh.easiereasyplace.gui;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import ses.csoh.easiereasyplace.config.MalilibSettings;
import fi.dy.masa.malilib.config.IConfigBase;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.interfaces.IConfigGuiAllTab;
import fi.dy.masa.malilib.util.StringUtils;
import net.minecraft.client.Minecraft;

import java.util.List;

/** A native MaLiLib configuration screen with categorized tabs, matching Litematica/Tweakeroo navigation. */
public final class EepMalilibConfigScreen extends GuiConfigsBase implements IConfigGuiAllTab {
    private static ConfigTab currentTab = ConfigTab.ALL;

    public EepMalilibConfigScreen() {
        super(10, 50, EasierEasyPlaceClient.MOD_ID, null, "easiereasyplace.gui.title.configs");
        MalilibSettings.loadFromPersistentConfig();
    }

    @Override
    public void initGui() {
        super.initGui();
        this.clearOptions();

        int x = 10;
        int y = 26;
        for (ConfigTab tab : ConfigTab.values()) {
            x += this.createTabButton(x, y, tab);
        }

        int bottomY = this.getScreenHeight() - 25;
        String whitelistLabel = StringUtils.translate("easiereasyplace.gui.button.whitelist");
        String fluidLabel = StringUtils.translate("easiereasyplace.gui.button.fluidMaterials");
        int whitelistWidth = Math.max(110, this.getStringWidth(whitelistLabel) + 16);
        int fluidWidth = Math.max(120, this.getStringWidth(fluidLabel) + 16);

        this.addButton(new ButtonGeneric(10, bottomY, whitelistWidth, 20, whitelistLabel),
                (button, mouseButton) -> Minecraft.getInstance().setScreenAndShow(
                        new BlockPickerScreen(this, BlockPickerScreen.PickerMode.WHITELIST)));
        this.addButton(new ButtonGeneric(15 + whitelistWidth, bottomY, fluidWidth, 20, fluidLabel),
                (button, mouseButton) -> Minecraft.getInstance().setScreenAndShow(
                        new BlockPickerScreen(this, BlockPickerScreen.PickerMode.FLUID_MATERIALS)));
    }

    private int createTabButton(int x, int y, ConfigTab tab) {
        String label = StringUtils.translate(tab.translationKey);
        int width = Math.max(54, this.getStringWidth(label) + 14);
        ButtonGeneric button = new ButtonGeneric(x, y, width, 20, label);
        button.setEnabled(tab != currentTab);
        this.addButton(button, (btn, mouseButton) -> {
            if (currentTab != tab) {
                MalilibSettings.saveToPersistentConfig();
                currentTab = tab;
                this.reCreateListWidget();
                if (this.getListWidget() != null) {
                    this.getListWidget().resetScrollbarPosition();
                }
                this.initGui();
            }
        });
        return width + 2;
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        return ConfigOptionWrapper.createFor(currentTab.options);
    }

    @Override
    public boolean useAllTab() {
        return true;
    }

    @Override
    public List<ConfigOptionWrapper> getAllConfigs() {
        return ConfigOptionWrapper.createFor(MalilibSettings.OPTIONS);
    }

    @Override
    protected void onSettingsChanged() {
        MalilibSettings.saveToPersistentConfig();
        super.onSettingsChanged();
    }

    @Override
    public void removed() {
        MalilibSettings.saveToPersistentConfig();
        super.removed();
    }

    private enum ConfigTab {
        ALL("easiereasyplace.gui.tab.all", MalilibSettings.OPTIONS),
        PLACEMENT("easiereasyplace.gui.tab.placement", MalilibSettings.PLACEMENT_OPTIONS),
        MINING("easiereasyplace.gui.tab.mining", MalilibSettings.MINING_OPTIONS),
        FLUID("easiereasyplace.gui.tab.fluid", MalilibSettings.FLUID_OPTIONS),
        HOTKEYS("easiereasyplace.gui.tab.hotkeys", MalilibSettings.HOTKEY_OPTIONS);

        private final String translationKey;
        private final List<IConfigBase> options;

        ConfigTab(String translationKey, List<IConfigBase> options) {
            this.translationKey = translationKey;
            this.options = options;
        }
    }
}
