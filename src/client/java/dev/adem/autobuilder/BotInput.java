package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;

/** Replaces the keyboard while the builder runs. Takes a direction in world space. */
class BotInput extends ClientInput {
	private double x, z;
	private boolean jump, sprint, sneak;

	void set(double x, double z, boolean jump, boolean sprint, boolean sneak) {
		this.x = x;
		this.z = z;
		this.jump = jump;
		this.sprint = sprint;
		this.sneak = sneak;
	}

	@Override
	public void tick() {
		double yaw = Math.toRadians(Minecraft.getInstance().player.getYRot());
		double sin = Math.sin(yaw), cos = Math.cos(yaw);
		double strafe = x * cos + z * sin, forward = -x * sin + z * cos;
		// The game stretches diagonal input to a square; undo that so speed is the same in every direction.
		double length = Math.sqrt(strafe * strafe + forward * forward);
		double fix = length < 1.0E-4 ? 0 : Math.max(Math.abs(strafe), Math.abs(forward)) / length;
		moveVector = new Vec2((float) (strafe * fix), (float) (forward * fix));
		keyPresses = new Input(forward > 0.1, forward < -0.1, strafe > 0.1, strafe < -0.1, jump, sneak, sprint && forward > 0.7 * length);
	}

	/** Auto-jump would carry the player over edges. */
	@Override
	public void makeJump() {}
}
