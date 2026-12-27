package dev.adem.autobuilder.test.mixin;

import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tests only: no slowing down because nobody touches the mouse. */
@Mixin(FramerateLimitTracker.class)
public class FastFrames {
	@Inject(method = "getFramerateLimit", at = @At("HEAD"), cancellable = true)
	private void autobuilder$fast(CallbackInfoReturnable<Integer> cir) {
		cir.setReturnValue(260);
	}
}
