package dev.adem.autobuilder.test.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fast tests only: water and fire do not need to move. */
@Mixin(TextureAtlas.class)
public class StillTextures {
	@Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
	private void autobuilder$still(CallbackInfo ci) {
		if (dev.adem.autobuilder.test.PlayTest.SPEED >= 20) ci.cancel();
	}
}
