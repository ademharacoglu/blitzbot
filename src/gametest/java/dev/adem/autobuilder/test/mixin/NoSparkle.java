package dev.adem.autobuilder.test.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fast tests only: no drips and sparks around the player. */
@Mixin(ClientLevel.class)
public class NoSparkle {
	@Inject(method = "animateTick", at = @At("HEAD"), cancellable = true)
	private void autobuilder$none(int x, int y, int z, CallbackInfo ci) {
		if (dev.adem.autobuilder.test.PlayTest.SPEED >= 20) ci.cancel();
	}
}
