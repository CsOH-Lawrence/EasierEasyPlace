package ses.csoh.easiereasyplace.mixin;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ses.csoh.easiereasyplace.EasierEasyPlaceClient;

@Mixin(KeyMapping.class)
abstract class KeyMappingMixin {
    @Inject(method = "setDown", at = @At("HEAD"))
    private void easiereasyplace$onAttackKeyReleased(boolean down, CallbackInfo ci) {
        if (down) {
            return;
        }
        KeyMapping mapping = (KeyMapping) (Object) this;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.options != null && mapping == minecraft.options.keyAttack
                && mapping.isDown()) {
            EasierEasyPlaceClient.EASY_MINING.onAttackKeyReleased();
        }
    }
}
