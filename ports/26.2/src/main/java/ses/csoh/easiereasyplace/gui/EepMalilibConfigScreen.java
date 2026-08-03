package ses.csoh.easiereasyplace.gui;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import ses.csoh.easiereasyplace.config.MalilibSettings;
import fi.dy.masa.malilib.gui.button.ButtonGeneric;
import fi.dy.masa.malilib.gui.GuiConfigsBase;
import fi.dy.masa.malilib.gui.interfaces.IConfigGuiAllTab;
import net.minecraft.client.Minecraft;

import java.util.List;

/** A native MaLiLib configuration screen, intentionally matching Litematica/Tweakeroo navigation. */
public final class EepMalilibConfigScreen extends GuiConfigsBase implements IConfigGuiAllTab {
    public EepMalilibConfigScreen() {
        super(10, 50, EasierEasyPlaceClient.MOD_ID, null, "更轻松的轻松放置");
        MalilibSettings.loadFromPersistentConfig();
    }

    @Override
    public void initGui() {
        super.initGui();
        int y = this.getScreenHeight() - 25;
        this.addButton(new ButtonGeneric(10, y, 120, 20, "方块白名单"),
                (button, mouseButton) -> Minecraft.getInstance().setScreenAndShow(
                        new BlockPickerScreen(this, BlockPickerScreen.PickerMode.WHITELIST)));
        this.addButton(new ButtonGeneric(135, y, 140, 20, "排流体填充物"),
                (button, mouseButton) -> Minecraft.getInstance().setScreenAndShow(
                        new BlockPickerScreen(this, BlockPickerScreen.PickerMode.FLUID_MATERIALS)));
    }

    @Override
    public List<ConfigOptionWrapper> getConfigs() {
        return ConfigOptionWrapper.createFor(MalilibSettings.OPTIONS);
    }

    @Override
    public boolean useAllTab() {
        return true;
    }

    @Override
    public List<ConfigOptionWrapper> getAllConfigs() {
        return getConfigs();
    }

    @Override
    protected void onSettingsChanged() {
        MalilibSettings.saveToPersistentConfig();
        super.onSettingsChanged();
    }
}
