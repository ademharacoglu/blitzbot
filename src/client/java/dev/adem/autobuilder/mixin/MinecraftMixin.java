package dev.adem.autobuilder.mixin;

import dev.adem.autobuilder.AutoBuilder;
import dev.adem.autobuilder.Tempo;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public class MinecraftMixin {
	/** Vanilla aborts block breaking every tick the attack key is up, which would reset the builder's mining. */
	@Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
	private void autobuilder$keepMining(boolean down, CallbackInfo ci) {
		if (AutoBuilder.BOT.isRunning()) ci.cancel();
	}

	/** A slower world slows the client down with it, a faster one does not speed it up. */
	@Inject(method = "getTickTargetMillis", at = @At("RETURN"), cancellable = true)
	private void autobuilder$faster(float normal, CallbackInfoReturnable<Float> cir) {
		if (Tempo.rate() > 20) cir.setReturnValue(Math.min(cir.getReturnValueF(), 1000 / Tempo.rate()));
	}
}
