package dev.adem.autobuilder.test.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fast tests only: draws one frame in a hundred, as drawing took more than half of the time. */
@Mixin(Minecraft.class)
public class FewFrames {
	@Unique
	private int autobuilder$frames;

	@Inject(method = "renderFrame", at = @At("HEAD"), cancellable = true)
	private void autobuilder$skip(boolean advance, CallbackInfo ci) {
		Minecraft mc = (Minecraft) (Object) this;
		if (!advance || mc.level == null || dev.adem.autobuilder.test.PlayTest.SPEED < 20 || autobuilder$frames++ % 100 == 0) return;
		mc.level.update();
		ci.cancel();
	}
}
