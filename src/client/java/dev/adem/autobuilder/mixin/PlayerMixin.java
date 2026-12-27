package dev.adem.autobuilder.mixin;

import dev.adem.autobuilder.AutoBuilder;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
public class PlayerMixin {
	/** Gives the builder sneak-style edge protection at walking speed, so it cannot step off a ledge by accident. */
	@Inject(method = "isStayingOnGroundSurface", at = @At("HEAD"), cancellable = true)
	private void autobuilder$edgeGuard(CallbackInfoReturnable<Boolean> cir) {
		if ((Object) this instanceof LocalPlayer && AutoBuilder.BOT.guardEdges()) cir.setReturnValue(true);
	}
}
