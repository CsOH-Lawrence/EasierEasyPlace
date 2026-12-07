package ses.csoh.easiereasyplace.mixin;

import ses.csoh.easiereasyplace.EasierEasyPlaceClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Prevents the original crosshair block from also receiving the click when easy mining handles it. */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void easiereasyplace$startEasyMining(CallbackInfoReturnable<Boolean> cir) {
        if (EasierEasyPlaceClient.EASY_MINING.tryStart((Minecraft) (Object) this)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void easiereasyplace$continueEasyMining(boolean attackKeyDown, CallbackInfo ci) {
        if (EasierEasyPlaceClient.EASY_MINING.handleAttackTick((Minecraft) (Object) this, attackKeyDown)) {
            ci.cancel();
        }
    }

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void easiereasyplace$startEasyPlacement(CallbackInfo ci) {
        if (EasierEasyPlaceClient.EASY_PLACEMENT.tryStart((Minecraft) (Object) this)) {
            ci.cancel();
        }
    }
}
