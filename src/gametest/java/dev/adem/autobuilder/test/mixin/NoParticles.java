package dev.adem.autobuilder.test.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fast tests only: the bubble columns alone took a quarter of the time. */
@Mixin(ParticleEngine.class)
public class NoParticles {
	@Inject(method = "add", at = @At("HEAD"), cancellable = true)
	private void autobuilder$none(Particle p, CallbackInfo ci) {
		if (dev.adem.autobuilder.test.PlayTest.SPEED >= 20) ci.cancel();
	}
}
