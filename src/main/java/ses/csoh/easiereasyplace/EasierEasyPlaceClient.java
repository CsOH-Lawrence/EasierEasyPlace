package ses.csoh.easiereasyplace;

import ses.csoh.easiereasyplace.config.EepConfig;
import ses.csoh.easiereasyplace.config.MalilibSettings;
import ses.csoh.easiereasyplace.mining.EasyMiningController;
import ses.csoh.easiereasyplace.placement.EasyPlacementController;
import fi.dy.masa.malilib.event.InputEventHandler;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

public final class EasierEasyPlaceClient implements ClientModInitializer {
    public static final String MOD_ID = "easiereasyplace";
    public static final EepConfig CONFIG = EepConfig.load();
    public static final EasyMiningController EASY_MINING = new EasyMiningController(CONFIG);
    public static final EasyPlacementController EASY_PLACEMENT = new EasyPlacementController(CONFIG);

    private boolean wasInWorld;

    @Override
    public void onInitializeClient() {
        MalilibSettings.initialize();
        InputEventHandler.getKeybindManager().registerKeybindProvider(MalilibSettings.KEYBIND_PROVIDER);
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
    }

    private void onClientTick(Minecraft minecraft) {
        boolean inWorld = minecraft.level != null && minecraft.player != null;
        if (!inWorld && wasInWorld) {
            EASY_MINING.reset();
            EASY_PLACEMENT.reset();
        }
        wasInWorld = inWorld;

        EASY_MINING.tick(minecraft);
        EASY_PLACEMENT.tick();
    }
}
