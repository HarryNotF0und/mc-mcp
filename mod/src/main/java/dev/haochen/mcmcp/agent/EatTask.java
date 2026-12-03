package dev.haochen.mcmcp.agent;

import net.minecraft.world.item.Item;
import org.jetbrains.annotations.Nullable;

/**
 * Eats like a player (hold, use, 1.6 s per item for most food) until the food bar is full,
 * {@code max} items are eaten, or the food runs out. Without {@code item} it picks food with no
 * side effects that wastes the least.
 */
public final class EatTask extends AgentTask {
	@Nullable
	private final Item item;
	private final int max;
	private int eaten;
	private boolean eating;

	public EatTask(AgentPlayer agent, @Nullable Item item, int max) {
		super(agent);
		this.item = item;
		this.max = max;
	}

	@Override
	public Status tick() {
		if (eating) {
			if (agent.isUsingItem()) {
				return Status.RUNNING;
			}
			eating = false;
			eaten++;
			report();
		}
		if (eaten >= max || agent.getFoodData().getFoodLevel() >= 20 && (item == null || eaten > 0)) {
			return done();
		}
		int slot = Food.choose(agent, item, item != null);
		if (slot < 0) {
			if (eaten > 0) {
				result.addProperty("note", "ran out of food");
				return done();
			}
			throw new Failure(item != null ? "no " + Inventories.id(item) + " (or it is not food)"
					: "no food without side effects in the inventory; name one with item to eat it anyway");
		}
		agent.stop();
		if (!Food.start(agent, slot)) {
			if (eaten == 0) {
				throw new Failure("cannot eat now (food level " + agent.getFoodData().getFoodLevel() + "/20)");
			}
			return done();
		}
		eating = true;
		return Status.RUNNING;
	}

	private Status done() {
		report();
		return Status.DONE;
	}

	private void report() {
		result.addProperty("eaten", eaten);
		result.addProperty("food", agent.getFoodData().getFoodLevel());
		result.addProperty("saturation", Math.round(agent.getFoodData().getSaturationLevel() * 10) / 10.0);
		result.addProperty("health", agent.getHealth());
	}

	@Override
	public void abort() {
		agent.releaseUsingItem();
		super.abort();
	}
}
