package dev.haochen.mcmcp.agent;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** Choosing and eating food the way a player does (hold it, use it, wait for the eat time). */
public final class Food {
	private Food() {
	}

	@Nullable
	public static FoodProperties of(ItemStack stack) {
		return stack.get(DataComponents.FOOD);
	}

	/** Food with no side effects (rotten flesh, spider eyes, raw chicken, pufferfish... have effects). */
	public static boolean safe(ItemStack stack) {
		FoodProperties f = of(stack);
		return f != null && f.effects().isEmpty();
	}

	/**
	 * Inventory slot of the food to eat: {@code wanted} if given; otherwise the safe food whose
	 * nutrition best fits the hunger gap (least waste, then most saturation). With {@code desperate}
	 * foods with side effects are allowed too. -1 if there is none.
	 */
	public static int choose(AgentPlayer agent, @Nullable Item wanted, boolean desperate) {
		Inventory inv = agent.getInventory();
		int gap = 20 - agent.getFoodData().getFoodLevel();
		int best = -1;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < inv.items.size(); i++) {
			ItemStack s = inv.items.get(i);
			FoodProperties f = of(s);
			if (f == null || (wanted != null ? !s.is(wanted) : !(safe(s) || desperate))) {
				continue;
			}
			double score = -Math.abs(gap - f.nutrition()) + f.saturation() * 0.1 - (safe(s) ? 0 : 100);
			if (score > bestScore) {
				bestScore = score;
				best = i;
			}
		}
		return best;
	}

	/** Starts eating the stack in {@code slot}; false if the agent cannot eat now (full). */
	public static boolean start(AgentPlayer agent, int slot) {
		Inventory inv = agent.getInventory();
		Inventories.toHand(inv, slot);
		ItemStack stack = inv.getSelected();
		var result = stack.use(agent.serverLevel(), agent, InteractionHand.MAIN_HAND);
		if (result.getObject() != stack) {
			inv.setItem(inv.selected, result.getObject());
		}
		return agent.isUsingItem();
	}
}
