package dev.haochen.mcmcp.agent;

import com.google.gson.JsonObject;
import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;

import java.util.Map;

/**
 * Walks within reach of a container and lists it, puts items in, or takes items out. Item counts
 * of -1 mean "all of it". {@code all} with deposit moves everything except tools, weapons, armor
 * and food.
 */
public final class ContainerTask extends AgentTask {
	public enum Action {
		LIST, DEPOSIT, WITHDRAW
	}

	private final BlockPos pos;
	private final Action action;
	private final Map<Item, Integer> items;
	private final boolean all;
	private GotoTask approach;

	public ContainerTask(AgentPlayer agent, BlockPos pos, Action action, Map<Item, Integer> items, boolean all) {
		super(agent);
		this.pos = pos.immutable();
		this.action = action;
		this.items = items;
		this.all = all;
	}

	@Override
	public Status tick() {
		if (approach == null) {
			container();
			approach = new GotoTask(agent, Pathfinder.withinReach(pos, MineTask.REACH - 0.3), "the container at " + pos.toShortString(), false);
		}
		if (approach.tick() == Status.RUNNING) {
			return Status.RUNNING;
		}
		Container c = container();
		agent.stop();
		agent.lookAt(pos);
		agent.swing(InteractionHand.MAIN_HAND);
		JsonObject moved = new JsonObject();
		switch (action) {
			case DEPOSIT -> deposit(c, moved);
			case WITHDRAW -> withdraw(c, moved);
			case LIST -> {
			}
		}
		if (action != Action.LIST) {
			result.add("moved", moved);
			java.util.Map<Item, Integer> counts = new java.util.LinkedHashMap<>();
			moved.entrySet().forEach(e -> counts.put(Inventories.item(e.getKey()), e.getValue().getAsInt()));
			if (!counts.isEmpty()) {
				agent.activity(net.minecraft.network.chat.Component.translatable(action == Action.DEPOSIT ? "mcmcp.activity.deposited" : "mcmcp.activity.withdrew",
						AgentView.items(counts), agent.serverLevel().getBlockState(pos).getBlock().getName()));
			}
		}
		result.addProperty("container", Blocks.id(agent.serverLevel().getBlockState(pos)));
		result.add("contents", Containers.contents(c));
		result.add("inventory", Inventories.summary(agent.getInventory()));
		return Status.DONE;
	}

	private Container container() {
		Container c = Containers.at(agent.serverLevel(), pos);
		if (c == null) {
			throw new Failure("no container at " + pos.toShortString() + " ("
					+ Blocks.id(agent.serverLevel().getBlockState(pos)) + ")");
		}
		return c;
	}

	private void deposit(Container c, JsonObject moved) {
		Inventory inv = agent.getInventory();
		boolean full = false;
		for (int i = 0; i < inv.items.size(); i++) {
			ItemStack s = inv.items.get(i);
			if (s.isEmpty() || !(all ? bulk(s) : items.containsKey(s.getItem()))) {
				continue;
			}
			Item item = s.getItem();
			int want = all ? s.getCount() : remaining(item, moved);
			if (want <= 0) {
				continue;
			}
			ItemStack part = s.split(Math.min(want, s.getCount()));
			int n = Containers.insert(c, part);
			if (!part.isEmpty()) {
				s.grow(part.getCount());
			}
			if (s.isEmpty()) {
				inv.items.set(i, ItemStack.EMPTY);
			}
			if (n > 0) {
				moved.addProperty(Inventories.id(item), get(moved, item) + n);
			}
			if (!part.isEmpty()) {
				full = true;
			}
		}
		if (full) {
			result.addProperty("warning", "the container is full (or does not accept some items there)");
		}
		missing(moved, "the agent has");
	}

	private void withdraw(Container c, JsonObject moved) {
		Inventory inv = agent.getInventory();
		boolean full = false;
		boolean furnaceOutput = false;
		for (int i = 0; i < c.getContainerSize(); i++) {
			ItemStack s = c.getItem(i);
			if (s.isEmpty() || !(all || items.containsKey(s.getItem()))) {
				continue;
			}
			int want = all ? s.getCount() : remaining(s.getItem(), moved);
			if (want <= 0) {
				continue;
			}
			Item item = s.getItem();
			ItemStack part = s.split(Math.min(want, s.getCount()));
			int before = part.getCount();
			inv.add(part);
			int n = before - part.getCount();
			if (!part.isEmpty()) {
				s.grow(part.getCount());
			}
			if (s.isEmpty()) {
				c.setItem(i, ItemStack.EMPTY);
			}
			if (n > 0) {
				moved.addProperty(Inventories.id(item), get(moved, item) + n);
				furnaceOutput |= c instanceof AbstractFurnaceBlockEntity && i == 2;
			}
			if (!part.isEmpty()) {
				full = true;
			}
		}
		c.setChanged();
		if (furnaceOutput) {
			((AbstractFurnaceBlockEntity) c).awardUsedRecipesAndPopExperience(agent);
		}
		if (full) {
			result.addProperty("warning", "the agent's inventory is full");
		}
		missing(moved, "the container has");
	}

	/** Not tools, weapons, armor or food: what you would put away in a chest. */
	private static boolean bulk(ItemStack s) {
		return !s.isDamageableItem() && Food.of(s) == null;
	}

	private int remaining(Item item, JsonObject moved) {
		int want = items.get(item);
		return want < 0 ? Integer.MAX_VALUE : want - get(moved, item);
	}

	private static int get(JsonObject moved, Item item) {
		String id = Inventories.id(item);
		return moved.has(id) ? moved.get(id).getAsInt() : 0;
	}

	private void missing(JsonObject moved, String what) {
		if (all) {
			return;
		}
		JsonObject short_ = new JsonObject();
		items.forEach((item, n) -> {
			int got = get(moved, item);
			if (n >= 0 ? got < n : got == 0) {
				short_.addProperty(Inventories.id(item), got);
			}
		});
		if (!short_.isEmpty()) {
			result.add("short", short_);
			result.addProperty("note", "\"short\" lists items where fewer moved than asked (" + what + " fewer, or there was no room)");
		}
	}
}
