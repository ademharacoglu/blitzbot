package dev.adem.autobuilder;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** Turns the view on a damped spring, every frame, so it eases in and out instead of snapping from block to block. */
final class Camera {
	private static final double WORK_SPEED = 14, EXACT_SPEED = 45, WALK_SPEED = 8, MAX_TURN = 1500, WALK_PITCH = 22;

	private Vec3 spot;
	private int hold;
	/** Look exactly this way, yaw and pitch, instead of at a spot. */
	float[] exact;
	private float walkYaw = Float.NaN;
	private double yawSpeed, pitchSpeed;
	private double last = Double.NaN;

	/** Once per tick. {@code look} is the block being worked on, {@code yaw} the walking direction or NaN. */
	void aim(Vec3 look, float yaw) {
		if (look != null) {
			// Glide between blocks that follow each other quickly.
			spot = spot == null ? look : spot.lerp(look, 0.5);
			hold = 8;
		} else if (hold > 0 && --hold == 0) {
			spot = null;
		}
		walkYaw = yaw;
	}

	void rest() {
		last = Double.NaN;
		yawSpeed = pitchSpeed = 0;
		spot = null;
		exact = null;
		walkYaw = Float.NaN;
	}

	/** {@code now} is the game time in ticks, with the part of the tick that has passed. */
	void frame(LocalPlayer player, double now) {
		double dt = Double.isNaN(last) ? 0 : Mth.clamp((now - last) / 20, 0, 0.5);
		last = now;
		for (; dt > 0.005; dt -= 0.005) move(player, 0.005);
		move(player, dt);
	}

	private void move(LocalPlayer player, double dt) {
		double yawLeft = 0, pitchLeft = 0;
		if (exact != null) {
			yawLeft = Mth.wrapDegrees(exact[0] - player.getYRot());
			pitchLeft = exact[1] - player.getXRot();
		} else if (spot != null) {
			float[] to = Placer.lookAt(player.getEyePosition(), spot);
			yawLeft = Mth.wrapDegrees(to[0] - player.getYRot());
			pitchLeft = to[1] - player.getXRot();
			// Straight below, the direction means nothing and would spin the view.
			if (Math.abs(to[1]) > 75) yawLeft = 0;
		} else if (!Float.isNaN(walkYaw)) {
			yawLeft = Mth.wrapDegrees(walkYaw - player.getYRot());
			pitchLeft = WALK_PITCH - player.getXRot();
		} else {
			// Nothing to do for a moment: look up again instead of staring at the last block.
			pitchLeft = WALK_PITCH - player.getXRot();
		}
		double speed = exact != null ? EXACT_SPEED : spot != null ? WORK_SPEED : WALK_SPEED;
		yawSpeed = Mth.clamp(yawSpeed + (speed * speed * yawLeft - 2 * speed * yawSpeed) * dt, -MAX_TURN, MAX_TURN);
		pitchSpeed = Mth.clamp(pitchSpeed + (speed * speed * pitchLeft - 2 * speed * pitchSpeed) * dt, -MAX_TURN, MAX_TURN);
		// The game's own mouse turning, which works in steps of 0.15 degrees.
		player.turn(yawSpeed * dt / 0.15, pitchSpeed * dt / 0.15);
	}
}
