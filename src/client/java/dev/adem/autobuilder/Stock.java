package dev.adem.autobuilder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;

/** What the player carries, loose and inside shulker boxes, and how to get it into the hand. */
public final class Stock {
	public static final int SLOTS = 36;
	/** Cheap full blocks used for scaffolding, in order of preference. */
	public static final List<Item> SCAFFOLD = List.of(Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.COBBLED_DEEPSLATE, Items.STONE,
		Items.DEEPSLATE, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF, Items.BLACKSTONE, Items.END_STONE, Items.SANDSTONE,
		Items.OAK_PLANKS, Items.SPRUCE_PLANKS, Items.BIRCH_PLANKS, Items.JUNGLE_PLANKS, Items.ACACIA_PLANKS, Items.DARK_OAK_PLANKS,
		Items.MANGROVE_PLANKS, Items.CHERRY_PLANKS, Items.PALE_OAK_PLANKS, Items.STONE_BRICKS, Items.SMOOTH_STONE);

	private final Minecraft mc;
	/** Loose items. */
	public final Map<Item, Integer> loose = new HashMap<>();
	/** Items inside carried shulker boxes. */
	public final Map<Item, Integer> boxed = new HashMap<>();
	private int nextSlot;

	public Stock(Minecraft mc) {
		this.mc = mc;
	}

	private Inventory inventory() {
		return mc.player.getInventory();
	}

	public boolean creative() {
		return mc.player.hasInfiniteMaterials();
	}

	// Container components are immutable. Recount hundreds of boxed stacks only when one changes.
	private final ItemContainerContents[] cached = new ItemContainerContents[SLOTS];
	private final boolean[] loaded = new boolean[SLOTS];

	public void recount() {
		loose.clear();
		boolean changed = false;
		for (int i = 0; i < SLOTS; i++) {
			ItemStack s = inventory().getItem(i);
			ItemContainerContents c = isBox(s) ? contents(s) : ItemContainerContents.EMPTY;
			if (cached[i] != c) {
				cached[i] = c;
				loaded[i] = c != ItemContainerContents.EMPTY && c.nonEmptyItems().iterator().hasNext();
				changed = true;
			}
			if (!s.isEmpty() && !loaded[i]) loose.merge(s.getItem(), s.getCount(), Integer::sum);
		}
		if (!changed) return;
		boxed.clear();
		for (int i = 0; i < SLOTS; i++) if (loaded[i])
			for (var in : cached[i].nonEmptyItems()) boxed.merge(in.item().value(), in.count(), Integer::sum);
	}

	public int loose(Item item) {
		return loose.getOrDefault(item, 0);
	}

	public int total(Item item) {
		return loose(item) + boxed.getOrDefault(item, 0);
	}

	public boolean has(Item item) {
		return creative() || total(item) > 0;
	}

	public static boolean isBox(ItemStack s) {
		return s.getItem() instanceof BlockItem b && b.getBlock() instanceof ShulkerBoxBlock;
	}

	private static ItemContainerContents contents(ItemStack s) {
		return s.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY);
	}

	public int boxCount() {
		int n = 0;
		for (int i = 0; i < SLOTS; i++) if (isBox(inventory().getItem(i))) n += inventory().getItem(i).getCount();
		return n;
	}

	boolean canMerge(ItemStack drop) {
		for (int i = 0; i < SLOTS; i++) {
			ItemStack s = inventory().getItem(i);
			if (s.getCount() < s.getMaxStackSize() && ItemStack.isSameItemSameComponents(s, drop)) return true;
		}
		return false;
	}

	public int freeSlots() {
		int n = 0;
		for (int i = 0; i < SLOTS; i++) if (inventory().getItem(i).isEmpty()) n++;
		return n;
	}

	private int slot(Predicate<ItemStack> test) {
		int selected = inventory().getSelectedSlot();
		if (test.test(inventory().getItem(selected))) return selected;
		for (int i = 0; i < SLOTS; i++) if (test.test(inventory().getItem(i))) return i;
		return -1;
	}

	public boolean holdBoxWith(Item item) {
		int best = -1, most = 0;
		for (int i = 0; i < SLOTS; i++) {
			if (!loaded[i]) continue;
			int available = 0;
			for (var in : cached[i].nonEmptyItems()) if (in.item().value() == item) available += in.count();
			if (available > most) {
				best = i;
				most = available;
			}
		}
		return best >= 0 && holdSlot(best);
	}

	boolean holdNoHead() {
		var heads = net.minecraft.tags.ItemTags.NOTE_BLOCK_TOP_INSTRUMENTS;
		return !mc.player.getMainHandItem().is(heads) || holdSlot(slot(s -> !s.is(heads)));
	}

	boolean emptyHands() {
		if (!mc.player.getOffhandItem().isEmpty()) return false;
		int empty = slot(ItemStack::isEmpty);
		return empty >= 0 && holdSlot(empty);
	}

	/** Filling one bucket of a stack needs a free slot, or the full one falls on the ground. A single one is replaced in place. */
	public boolean roomForBucket() {
		return creative() || freeSlots() > 0 || slot(s -> s.is(Items.BUCKET) && s.getCount() == 1) >= 0;
	}

	/** Brings a loose item into the main hand. A box with contents is never used up as a building block. */
	public boolean hold(Item item) {
		if (item == Items.BUCKET && freeSlots() == 0) {
			int single = slot(s -> s.is(item) && s.getCount() == 1);
			if (single >= 0) return holdSlot(single);
		}
		if (!creative() && mc.player.getMainHandItem().is(item) && Placer.sure(mc.player) <= 0) {
			// Used up, only the answer is still on its way. Go on with the next stack.
			for (int i = 0; i < 9; i++) if (i != inventory().getSelectedSlot() && inventory().getItem(i).is(item) && !isBox(inventory().getItem(i))) return holdSlot(i);
			return false;
		}
		int slot = slot(s -> s.is(item) && !(isBox(s) && contents(s).nonEmptyItemCopyStream().findAny().isPresent()));
		if (slot >= 0) return holdSlot(slot);
		if (!creative()) return false;
		int bar = hotbarSlot();
		ItemStack stack = new ItemStack(item, item.getDefaultMaxStackSize());
		inventory().setItem(bar, stack);
		Hand.handleCreativeModeItemAdd(stack, SLOTS + bar);
		inventory().setSelectedSlot(bar);
		return true;
	}

	/** The carried tool that mines this fastest, or whatever is held when none helps. */
	public void holdToolFor(BlockState state) {
		holdToolFor(state, false);
	}

	/** Some servers have pickaxes that break 3x3 at once. In a finished build that would be a disaster. */
	public static boolean isArea(ItemStack s) {
		if (!s.is(net.minecraft.tags.ItemTags.PICKAXES)) return false;
		String name = s.getHoverName().getString().toLowerCase(java.util.Locale.ROOT);
		return name.contains("amethyst") || name.contains("3x3");
	}

	/** About to break. It is kept, so it can still be repaired. */
	private static boolean isWorn(ItemStack s) {
		return s.isDamageableItem() && s.getDamageValue() >= s.getMaxDamage() - 10;
	}

	public boolean holdArea() {
		int slot = slot(s -> isArea(s) && !isWorn(s));
		return slot >= 0 && holdSlot(slot);
	}

	public boolean hasArea() {
		return slot(s -> isArea(s) && !isWorn(s)) >= 0;
	}

	private static final Set<Item> NO_MEAL = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.POISONOUS_POTATO, Items.PUFFERFISH, Items.CHICKEN,
		Items.CHORUS_FRUIT, Items.SUSPICIOUS_STEW, Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE);

	/** The most filling food carried, or null. */
	public Item food(boolean inBoxes) {
		Item best = null;
		int most = 0;
		for (Item i : (inBoxes ? boxed : loose).keySet()) {
			var f = i.components().get(DataComponents.FOOD);
			if (f == null || NO_MEAL.contains(i) || f.nutrition() <= most) continue;
			most = f.nutrition();
			best = i;
		}
		return best;
	}

	private static final Set<Item> JUNK = Set.of(Items.DIRT, Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.STONE, Items.DEEPSLATE, Items.ANDESITE,
		Items.DIORITE, Items.GRANITE, Items.TUFF, Items.GRAVEL, Items.FLINT, Items.CALCITE, Items.SMOOTH_BASALT, Items.CLAY_BALL, Items.DRIPSTONE_BLOCK,
		Items.POINTED_DRIPSTONE, Items.SAND, Items.SANDSTONE, Items.MAGMA_BLOCK);

	/** A stack that digging brought up and nobody needs. Two stacks stay for scaffolding. */
	private int junkSlot(Map<Item, Integer> needed) {
		for (int i = SLOTS - 1; i >= 0; i--) {
			ItemStack s = inventory().getItem(i);
			if (!JUNK.contains(s.getItem()) || total(s.getItem()) - s.getCount() < needed.getOrDefault(s.getItem(), 0)) continue;
			if (!SCAFFOLD.contains(s.getItem()) || scaffoldCount(needed) - s.getCount() >= 128) return i;
		}
		return -1;
	}

	public boolean hasJunk(Map<Item, Integer> needed) {
		return junkSlot(needed) >= 0;
	}

	public void dropJunk(Map<Item, Integer> needed) {
		int i = junkSlot(needed);
		if (i >= 0) Hand.handleContainerInput(mc.player.inventoryMenu.containerId, i < 9 ? SLOTS + i : i, 1, ContainerInput.THROW, mc.player);
	}

	public boolean holdToolFor(BlockState state, boolean area) {
		return holdToolFor(state, area, false);
	}

	boolean holdToolFor(BlockState state, boolean area, boolean melt) {
		if (creative()) return !melt;
		int best = -1;
		float speed = -1;
		for (int n = 0; n < SLOTS; n++) {
			int i = (n + inventory().getSelectedSlot()) % SLOTS;
			ItemStack s = inventory().getItem(i);
			if (isWorn(s) || melt && net.minecraft.world.item.enchantment.EnchantmentHelper.hasTag(s, net.minecraft.tags.EnchantmentTags.PREVENTS_ICE_MELTING)) continue;
			boolean wide = isArea(s);
			if (wide && !area) continue;
			float f = (s.getDestroySpeed(state) + (s.isCorrectToolForDrops(state) && state.requiresCorrectToolForDrops() ? 100 : 0)) * (wide ? 0.5F : 1);
			if (f > speed) {
				speed = f;
				best = i;
			}
		}
		return best >= 0 && holdSlot(best);
	}

	/** Takes the carried tool that does the most damage over time. */
	void holdWeapon() {
		int best = -1;
		double most = 0;
		for (int i = 0; i < SLOTS; i++) {
			ItemStack s = inventory().getItem(i);
			if (!s.isDamageableItem() || isWorn(s) || isArea(s)) continue;
			double[] n = {1, 4};
			s.forEachModifier(net.minecraft.world.entity.EquipmentSlot.MAINHAND, (what, by) -> {
				if (what.is(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) n[0] += by.amount();
				if (what.is(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED)) n[1] += by.amount();
			});
			// Invulnerable for half a second after every hit.
			double d = n[0] * Math.min(2, n[1]);
			if (n[0] > 1 && d > most) {
				most = d;
				best = i;
			}
		}
		if (best >= 0 && inventory().getSelectedSlot() != best) holdSlot(best);
	}

	/** Server round trip in ticks. */
	static int ping(LocalPlayer player) {
		var info = player.connection.getPlayerInfo(player.getUUID());
		return info == null ? 0 : Math.clamp((info.getLatency() + 49) / 50, 0, 40);
	}

	private int swapped = -1000;

	/**
	 * The answer to the last swap or placement shows the slot as it was then. Swapping before it has arrived would leave
	 * the wrong item on show, and later the wrong block in the build.
	 */
	boolean settling() {
		int last = Math.max(swapped, Placer.usedAt), since = mc.player.tickCount - last;
		return since > 0 && since <= 2 + ping(mc.player) || since == 0 && last == Placer.usedAt;
	}

	private boolean holdSlot(int slot) {
		if (slot < 9) {
			inventory().setSelectedSlot(slot);
			return true;
		}
		LocalPlayer player = mc.player;
		if (player.containerMenu != player.inventoryMenu) return false;
		if (settling()) return false;
		swapped = player.tickCount;
		int bar = hotbarSlot();
		Placer.note("swap " + slot + " " + inventory().getItem(slot) + " to " + bar + " " + inventory().getItem(bar));
		Hand.handleContainerInput(player.inventoryMenu.containerId, slot, bar, ContainerInput.SWAP, player);
		inventory().setSelectedSlot(bar);
		return true;
	}

	/** Hotbar slot to reuse: an empty one, else the next in turn that is no tool. */
	private int hotbarSlot() {
		for (int i = 0; i < 9; i++) if (inventory().getItem(i).isEmpty()) return i;
		for (int i = 0; i < 9; i++) {
			nextSlot = (nextSlot + 1) % 9;
			if (!inventory().getItem(nextSlot).isDamageableItem()) return nextSlot;
		}
		return nextSlot;
	}

	/** Loose blocks that the schematic does not need, usable as scaffolding. */
	public Item scaffoldItem(Map<Item, Integer> needed, boolean fromBoxes) {
		if (creative()) return Items.DIRT;
		for (Item i : SCAFFOLD) {
			if (total(i) > needed.getOrDefault(i, 0) && (fromBoxes ? boxed.getOrDefault(i, 0) : loose(i)) > 0) return i;
		}
		return null;
	}

	public int scaffoldCount(Map<Item, Integer> needed) {
		if (creative()) return 999;
		int n = 0;
		for (Item i : SCAFFOLD) n += Math.max(0, Math.min(loose(i), total(i) - needed.getOrDefault(i, 0)));
		return n;
	}

	/** Buckets and the last stack of scaffolding stay in the inventory. */
	private boolean keeps(ItemStack s, Map<Item, Integer> needed) {
		return s.is(Items.WATER_BUCKET) || s.is(Items.BUCKET)
			|| SCAFFOLD.contains(s.getItem()) && total(s.getItem()) > needed.getOrDefault(s.getItem(), 0) && scaffoldCount(needed) - s.getCount() < 32;
	}

	/** Each pour leaves a separate empty bucket in the selected slot. Merge them before fetching more. */
	private boolean mergeBuckets() {
		LocalPlayer player = mc.player;
		if (!player.containerMenu.getCarried().isEmpty()) return false;
		int first = -1;
		for (int i = 0; i < SLOTS; i++) {
			ItemStack stack = inventory().getItem(i);
			if (!stack.is(Items.BUCKET) || stack.getCount() >= stack.getMaxStackSize()) continue;
			int slot = i < 9 ? 54 + i : 18 + i;
			if (first < 0) {
				first = slot;
				continue;
			}
			for (int target : new int[] {slot, first, slot}) {
				Hand.handleContainerInput(player.containerMenu.containerId, target, 0, ContainerInput.PICKUP, player);
				if (player.containerMenu.getCarried().isEmpty()) break;
			}
			return true;
		}
		return false;
	}

	/** Puts one stack that is not used soon into the open box, when that has an empty slot. */
	private boolean putBack(Item first, Map<Item, Integer> needed, Set<Item> soon, boolean filling) {
		LocalPlayer player = mc.player;
		boolean room = false;
		for (int i = 0; i < 27; i++) room |= player.containerMenu.getSlot(i).getItem().isEmpty();
		if (!room) return false;
		for (int i = SLOTS - 1; i >= 0; i--) {
			ItemStack s = inventory().getItem(i);
			if (s.isEmpty() || isBox(s) || s.isDamageableItem() || s.is(first) || !filling && (soon.contains(s.getItem()) || needed.getOrDefault(s.getItem(), 0) >= 128) || keeps(s, needed) && !(loose(s.getItem()) > 1 && s.is(Items.WATER_BUCKET))) continue;
			Hand.handleContainerInput(player.containerMenu.containerId, i < 9 ? 54 + i : 18 + i, 0, ContainerInput.QUICK_MOVE, player);
			return true;
		}
		return false;
	}

	/**
	 * One click in an open shulker box. Takes {@code first} before anything else, then other needed items while there is room.
	 * With a full inventory it swaps the least useful stack instead, so a free slot for the box itself always remains.
	 */
	public boolean takeFromBox(Item first, Map<Item, Integer> needed, Set<Item> soon, boolean filling) {
		LocalPlayer player = mc.player;
		recount();
		int free = freeSlots(), best = -1, bestRank = 9;
		if (loose(Items.BUCKET) > 1 && mergeBuckets()) return true;
		for (int i = 0; i < 27; i++) {
			ItemStack s = player.containerMenu.getSlot(i).getItem();
			if (s.isEmpty()) continue;
			Item item = s.getItem();
			int want = item == first ? Math.max(needed.getOrDefault(item, 0), 64) : needed.getOrDefault(item, 0);
			if (item == Items.WATER_BUCKET) {
				if (first != item && !soon.contains(item)) continue;
				want = Math.min(want, 8);
			}
			if (loose(item) >= want) continue;
			int rank = item == first ? loose(item) == 0 || SCAFFOLD.contains(item) && loose(item) < 32 ? 0 : 1 : soon.contains(item) ? 2 : 3;
			if (filling && item != first || rank == 3 && (free < 10 || loose(item) > 0) || rank == 2 && free < 4
				|| rank == 1 && free < (filling ? 2 : item == Items.WATER_BUCKET ? 3 : 6)) continue;
			if (rank < bestRank) {
				bestRank = rank;
				best = i;
			}
		}
		if (best < 0) return false;
		// For a large transfer, make room once and carry more of the load on the return climb.
		int batch = filling && mc.hasSingleplayerServer() && needed.getOrDefault(first, 0) >= 640 ? 18 : filling ? 10 : needed.getOrDefault(first, 0) >= 256 ? 8 : 5;
		if (free < batch && bestRank < 2 && putBack(first, needed, soon, filling)) return true;
		if (free == 0 && !putBack(first, needed, Set.of(), filling)) return false;
		if (free == 0) return true;
		if (free > 1) {
			Hand.handleContainerInput(player.containerMenu.containerId, best, 0, ContainerInput.QUICK_MOVE, player);
			return true;
		}
		int bar = -1, score = -2;
		for (int i = 0; i < SLOTS; i++) {
			ItemStack s = inventory().getItem(i);
			if (s.isEmpty() || isBox(s) || s.isDamageableItem() || s.is(first)) continue;
			// Buckets and the last dirt only go when there is nothing else.
			int v = keeps(s, needed) ? -1 : (needed.containsKey(s.getItem()) ? 0 : 4) + (soon.contains(s.getItem()) ? 0 : 2) + (s.isDamageableItem() ? 0 : 1);
			if (v > score) {
				score = v;
				bar = i;
			}
		}
		if (bar < 0) return false;
		if (bar < 9) {
			Hand.handleContainerInput(player.containerMenu.containerId, best, bar, ContainerInput.SWAP, player);
		} else {
			for (int slot : new int[] {best, 18 + bar, best}) Hand.handleContainerInput(player.containerMenu.containerId, slot, 0, ContainerInput.PICKUP, player);
		}
		return true;
	}

	/** Throws one stack that is not needed away, to make room. */
	public void dropSurplus(Map<Item, Integer> needed) {
		LocalPlayer player = mc.player;
		for (int i = SLOTS - 1; i >= 0; i--) {
			ItemStack s = inventory().getItem(i);
			if (s.isEmpty() || !SCAFFOLD.contains(s.getItem()) || total(s.getItem()) - s.getCount() < needed.getOrDefault(s.getItem(), 0) || scaffoldCount(needed) <= s.getCount()) continue;
			Hand.handleContainerInput(player.inventoryMenu.containerId, i < 9 ? SLOTS + i : i, 1, ContainerInput.THROW, player);
			return;
		}
	}
}
