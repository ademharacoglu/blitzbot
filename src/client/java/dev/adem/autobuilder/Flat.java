package dev.adem.autobuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** The buttons of the builder: plain, main action, page tab, on/off switch or one choice of several. */
final class Flat extends Button {
	enum Look { PLAIN, MAIN, TAB, SWITCH, CHOICE }

	/** Set by the theme. */
	static int RAISED, HOVER, DARK, WINDOW, OFF, OFF_BOX, RIM;
	private final Look look;
	private boolean on;
	private ItemStack icon = ItemStack.EMPTY;
	private int corner = -1;

	Flat(Look look, String text, int x, int y, int w, int h, String help, Runnable run) {
		super(x, y, w, h, Component.literal(text), b -> run.run(), DEFAULT_NARRATION);
		this.look = look;
		if (help != null) setTooltip(Tooltip.create(Component.literal(help)));
	}

	Flat on(boolean v) {
		on = v;
		return this;
	}

	Flat icon(Item item) {
		icon = new ItemStack(item);
		return this;
	}

	/** Shows a small screen with this corner filled instead of text. */
	Flat corner(int c) {
		corner = c;
		return this;
	}

	Flat enabled(boolean v) {
		active = v;
		return this;
	}

	/** A box with its corner pixels left out. */
	static void box(GuiGraphicsExtractor g, int x, int y, int w, int h, int colour) {
		g.fill(x + 1, y, x + w - 1, y + 1, colour);
		g.fill(x, y + 1, x + w, y + h - 1, colour);
		g.fill(x + 1, y + h - 1, x + w - 1, y + h, colour);
	}

	/** A key cap with what the key does behind it. Returns where the next one can start. */
	static int key(GuiGraphicsExtractor g, Font font, net.minecraft.client.KeyMapping key, String does, int x, int y) {
		String name = key.getTranslatedKeyMessage().getString();
		int w = font.width(name) + 7;
		box(g, x, y, w, 12, Overlay.BLUE);
		box(g, x, y, w, 11, RAISED);
		g.text(font, name, x + 4, y + 2, Overlay.TEXT);
		g.text(font, does, x + w + 4, y + 2, Overlay.MUTED);
		return x + w + font.width(does) + 12;
	}

	/** What it sounds like depends on what it is. With the sounds off it clicks like any other button. */
	@Override
	public void playDownSound(net.minecraft.client.sounds.SoundManager manager) {
		if (!AutoBuilder.CONFIG.sounds || look == Look.PLAIN || look == Look.MAIN) super.playDownSound(manager);
		else if (look == Look.TAB) Sounds.page();
		else Sounds.flip(look == Look.CHOICE || !on);
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		Font font = Minecraft.getInstance().font;
		int x = getX(), y = getY(), w = getWidth(), h = getHeight(), ty = y + (h - 8) / 2;
		boolean lit = active && isHoveredOrFocused();
		int text = active ? Overlay.TEXT : OFF;
		String label = getMessage().getString();
		switch (look) {
			case MAIN -> {
				box(g, x, y, w, h, Overlay.BLUE);
				box(g, x, y, w, h - 2, !active ? RAISED : lit ? Overlay.GOOD : Overlay.ACCENT);
				int mark = x + (w - font.width(label)) / 2 - 13;
				if (mark >= x + 4) {
					if (label.equals("Pause")) {
						g.fill(mark, ty, mark + 2, ty + 7, DARK);
						g.fill(mark + 4, ty, mark + 6, ty + 7, DARK);
					} else for (int i = 0; i < 4; i++) g.fill(mark + i, ty + i, mark + i + 1, ty + 7 - i, DARK);
				}
				g.text(font, label, x + (w - font.width(label)) / 2, ty, active ? DARK : text, false);
			}
			case TAB -> {
				if (on || lit) box(g, x, y, w, h, on ? Overlay.BLUE : RAISED);
				if (on) g.fill(x, y + 3, x + 2, y + h - 3, Overlay.ACCENT);
				g.item(icon, x + 6, y + (h - 16) / 2);
				if (w > 40) g.text(font, label, x + 27, ty, Overlay.TEXT);
			}
			case SWITCH -> {
				if (lit) box(g, x - 4, y, w + 8, h, RAISED);
				g.text(font, font.plainSubstrByWidth(label, w - 26), x, ty, text);
				int sx = x + w - 20, sy = y + (h - 10) / 2;
				box(g, sx, sy, 20, 10, on ? Overlay.ACCENT : Overlay.TRACK);
				box(g, on ? sx + 11 : sx + 1, sy + 1, 8, 8, on ? DARK : Overlay.TEXT);
			}
			default -> {
				boolean chosen = look == Look.CHOICE && on;
				box(g, x, y, w, h, chosen ? Overlay.BLUE : DARK);
				box(g, x, y, w, h - 1, chosen ? Overlay.ACCENT : lit ? HOVER : active ? RAISED : OFF_BOX);
				if (active && !chosen) g.fill(x + 1, y, x + w - 1, y + 1, lit ? Overlay.ACCENT : RIM);
				if (corner >= 0) {
					int px = x + w / 2 - 9, py = y + h / 2 - 6, c = chosen ? DARK : text;
					g.outline(px, py, 18, 11, c);
					g.fill(corner % 2 == 0 ? px + 2 : px + 9, corner < 2 ? py + 2 : py + 6, corner % 2 == 0 ? px + 9 : px + 16, corner < 2 ? py + 5 : py + 9, c);
					break;
				}
				int room = icon.isEmpty() ? 0 : 18;
				label = font.plainSubstrByWidth(label, w - 2 - room);
				int lx = x + room + (w - room - font.width(label)) / 2;
				if (room > 0) g.item(icon, x + 3, y + (h - 16) / 2);
				g.text(font, label, lx, ty, chosen ? DARK : text, !chosen);
			}
		}
		// Reached with the keyboard: always a visible frame.
		if (isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard()) g.outline(x - 1, y - 1, w + 2, h + 2, Overlay.TEXT);
	}
}
