package dev.adem.autobuilder.test.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tests only: lets the client run more than 20 ticks per second, together with /tick rate on the server. */
@Mixin(Minecraft.class)
public class FastTicks {
	@Inject(method = "getTickTargetMillis", at = @At("HEAD"), cancellable = true)
	private void blitzbot$fast(float normal, CallbackInfoReturnable<Float> cir) {
		if (dev.adem.autobuilder.test.PlayTest.SPEED > 1) cir.setReturnValue(normal / dev.adem.autobuilder.test.PlayTest.SPEED);
	}
}
