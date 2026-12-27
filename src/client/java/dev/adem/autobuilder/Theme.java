package dev.adem.autobuilder;

/** The colours of the menu, the panel and the lines in the world. Every theme has neutrals, one accent, and a colour each for good and bad. */
public enum Theme {
	OCEAN("Ocean", 0xFF00E5FF, 0xFF46BFFF, 0xFF153475, 0xFF0647E8, 0xFFFF29DC, 0xFF00FFAC, 0xFF102D6A, 0xFF154AD0, 0xFF000316, 0xFF060F2D, 0xFF5682CB, 0xFF091638, 0xFF1A4FAD, 0xFF03081A),
	STONE("Stone", 0xFFFFD640, 0xFFBDBDBD, 0xFF5C5C5C, 0xFF9C7A12, 0xFFFF6F61, 0xFF7BE065, 0xFF454545, 0xFF5E5E5E, 0xFF1D1D1D, 0xFF2E2E2E, 0xFF8A8A8A, 0xFF363636, 0xFF6B6B6B, 0xFF1A1A1A),
	COPPER("Copper", 0xFFF08A5D, 0xFFC4B6AF, 0xFF5B4A42, 0xFF9A4A2B, 0xFFFF5C5C, 0xFF63C9A8, 0xFF493B35, 0xFF6A4B3E, 0xFF1C1614, 0xFF2B2320, 0xFF8D7A71, 0xFF372D29, 0xFF735A4F, 0xFF1A1513),
	MOSS("Moss", 0xFFA6DB4F, 0xFFB4C2A6, 0xFF46543A, 0xFF557A1E, 0xFFFF7A59, 0xFF7CF0B0, 0xFF37432D, 0xFF4D6139, 0xFF141A10, 0xFF20281A, 0xFF7C8B6E, 0xFF2A3322, 0xFF5B6F48, 0xFF131810),
	REDSTONE("Redstone", 0xFFFF5447, 0xFFC2B8B8, 0xFF554646, 0xFF99150D, 0xFFFFC53D, 0xFF7BE065, 0xFF443838, 0xFF693B38, 0xFF1A1414, 0xFF292121, 0xFF8A7B7B, 0xFF342A2A, 0xFF6C5555, 0xFF181313);

	final String title;
	final int accent;
	private final int muted, track, deep, bad, good, raised, hover, dark, window, off, offBox, rim, panel;

	Theme(String title, int accent, int muted, int track, int deep, int bad, int good, int raised, int hover, int dark, int window, int off, int offBox, int rim, int panel) {
		this.title = title;
		this.accent = accent;
		this.muted = muted;
		this.track = track;
		this.deep = deep;
		this.bad = bad;
		this.good = good;
		this.raised = raised;
		this.hover = hover;
		this.dark = dark;
		this.window = window;
		this.off = off;
		this.offBox = offBox;
		this.rim = rim;
		this.panel = panel;
	}

	public void apply() {
		Overlay.ACCENT = accent;
		Overlay.MUTED = muted;
		Overlay.TRACK = track;
		Overlay.BLUE = deep;
		Overlay.BAD = bad;
		Overlay.GOOD = good;
		Overlay.PANEL = panel;
		Flat.RAISED = raised;
		Flat.HOVER = hover;
		Flat.DARK = dark;
		Flat.WINDOW = window;
		Flat.OFF = off;
		Flat.OFF_BOX = offBox;
		Flat.RIM = rim;
	}
}
