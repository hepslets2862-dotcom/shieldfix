package shieldtickfix.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import shieldtickfix.ShieldTickFix;

@Mixin(Minecraft.class)
public abstract class ShieldTickFixMixin {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void shieldtickfix$startAttack(CallbackInfoReturnable<Boolean> cir) {
        if (ShieldTickFix.onAttackClick()) {
            cir.setReturnValue(false);
        }
    }
}
