package dev.adem.autobuilder;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

/** Stands in for the player when the game is asked what a click would place. It is never part of the world, so the real player need not be turned around for the question. */
final class Eyes extends Player {
	private static final ThreadLocal<Eyes> MINE = new ThreadLocal<>();

	private Eyes(Level level, com.mojang.authlib.GameProfile profile) {
		super(level, profile);
	}

	static Eyes of(Player real) {
		Eyes e = MINE.get();
		if (e == null || e.level() != real.level()) MINE.set(e = new Eyes(real.level(), real.getGameProfile()));
		e.setPos(real.position());
		e.setYRot(real.getYRot());
		e.setXRot(real.getXRot());
		return e;
	}

	private boolean sneaks;

	Eyes sneak(boolean on) {
		sneaks = on;
		return this;
	}

	@Override
	public boolean isShiftKeyDown() {
		return sneaks;
	}

	/** The game asks for the head, which only turns with the body in a real tick. */
	@Override
	public float getViewYRot(float partial) {
		return getYRot();
	}

	@Override
	public float getViewXRot(float partial) {
		return getXRot();
	}

	@Override
	public GameType gameMode() {
		return GameType.SURVIVAL;
	}
}
