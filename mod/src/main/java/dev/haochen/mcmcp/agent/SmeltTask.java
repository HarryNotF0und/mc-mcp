package dev.haochen.mcmcp.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Uses a furnace, smoker or blast furnace like a player: walks to it, takes out finished output,
 * puts in the input and enough fuel, and (with {@code wait}) stays until everything is smelted,
 * taking the output (and the experience).
 */
public final class SmeltTask extends AgentTask {
	private static final int IN = 0, FUEL = 1, OUT = 2;

	private final BlockPos pos;
	private final Item input;
	private final int count;
	@Nullable
	private final Item fuelWanted;
	private final boolean wait;
	private GotoTask approach;
	private AbstractFurnaceBlockEntity furnace;
	private Item output;
	private int expected;
	private int taken;
	private int idleTicks;
	private Item fuelUsed;
	private int fuelAdded;
	private int cookTicks;

	public SmeltTask(AgentPlayer agent, BlockPos pos, Item input, int count, @Nullable Item fuel, boolean wait) {
		super(agent);
		this.pos = pos.immutable();
		this.input = input;
		this.count = count;
		this.fuelWanted = fuel;
		this.wait = wait;
	}

	@Override
	public Status tick() {
		if (furnace == null) {
			if (approach == null) {
				furnace();
				approach = new GotoTask(agent, Pathfinder.withinReach(pos, MineTask.REACH - 0.3), "the furnace at " + pos.toShortString(), false);
			}
			if (approach.tick() == Status.RUNNING) {
				return Status.RUNNING;
			}
			agent.stop();
			load(furnace());
			if (!wait) {
				return Status.DONE;
			}
		}
		if (furnace.isRemoved()) {
			throw new Failure("the furnace at " + pos.toShortString() + " is gone");
		}
		takeOutput();
		if (taken >= expected) {
			result.addProperty("smelted", taken);
			return Status.DONE;
		}
		topUpFuel();
		boolean lit = agent.serverLevel().getBlockState(pos).getValue(AbstractFurnaceBlock.LIT);
		if (!lit && (furnace.getItem(IN).isEmpty() || furnace.getItem(FUEL).isEmpty())) {
			if (++idleTicks > 40) {
				result.addProperty("smelted", taken);
				result.addProperty("warning", furnace.getItem(IN).isEmpty()
						? "the input was used up (someone else took some?)"
						: "out of fuel with " + furnace.getItem(IN).getCount() + " left to smelt");
				return Status.DONE;
			}
		} else {
			idleTicks = 0;
		}
		return Status.RUNNING;
	}

	private AbstractFurnaceBlockEntity furnace() {
		if (!(agent.serverLevel().getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity f)) {
			throw new Failure("no furnace, smoker or blast furnace at " + pos.toShortString());
		}
		return f;
	}

	private void load(AbstractFurnaceBlockEntity f) {
		furnace = f;
		var level = agent.serverLevel();
		RecipeType<? extends AbstractCookingRecipe> type = f instanceof BlastFurnaceBlockEntity ? RecipeType.BLASTING
				: f instanceof SmokerBlockEntity ? RecipeType.SMOKING : RecipeType.SMELTING;
		var recipe = level.getRecipeManager().getRecipeFor(type, new SingleRecipeInput(new ItemStack(input)), level).orElse(null);
		if (recipe == null) {
			throw new Failure(Inventories.id(input) + " cannot be cooked in a " + Inventories.id(level.getBlockState(pos).getBlock().asItem()));
		}
		ItemStack result1 = recipe.value().getResultItem(level.registryAccess());
		output = result1.getItem();
		ItemStack in = f.getItem(IN);
		if (!in.isEmpty() && !in.is(input)) {
			throw new Failure("the furnace is busy with " + in.getCount() + " " + Inventories.id(in.getItem())
					+ "; wait or take it out with agent_container");
		}
		// Finished output from before is taken first (it is not counted as this job's).
		takeOutput();
		taken = 0;
		if (!f.getItem(OUT).isEmpty()) {
			throw new Failure("cannot take " + Inventories.id(f.getItem(OUT).getItem()) + " out of the furnace: inventory full");
		}
		Inventory inv = agent.getInventory();
		int have = Inventories.count(inv, input);
		int n = Math.min(Math.min(count, have), input.getDefaultMaxStackSize() - in.getCount());
		if (n <= 0) {
			throw new Failure(have == 0 ? "no " + Inventories.id(input) + " in the inventory" : "the furnace input slot is full");
		}
		cookTicks = recipe.value().getCookingTime();
		int needTicks = (n + in.getCount()) * cookTicks;
		Map<Item, Integer> fuels = AbstractFurnaceBlockEntity.getFuel();
		ItemStack fuelSlot = f.getItem(FUEL);
		// What is still burning counts too.
		int available = burnLeft() + (fuelSlot.isEmpty() ? 0 : fuelSlot.getCount() * fuels.getOrDefault(fuelSlot.getItem(), 0));
		int fuelAdded = 0;
		Item fuel = null;
		if (available < needTicks) {
			fuel = fuelSlot.isEmpty() ? chooseFuel(fuels) : fuelSlot.getItem();
			if (fuel == null || Inventories.count(inv, fuel) == 0) {
				throw new Failure(fuelSlot.isEmpty() ? "no fuel in the inventory (coal, charcoal, planks, logs, sticks...)"
						: "not enough fuel: the furnace burns " + Inventories.id(fuelSlot.getItem()) + " and the agent has none");
			}
			int per = fuels.get(fuel);
			int want = (needTicks - available + per - 1) / per;
			fuelAdded = move(inv, fuel, Math.min(want, fuel.getDefaultMaxStackSize() - fuelSlot.getCount()), FUEL);
			this.fuelAdded = fuelAdded;
			fuelUsed = fuel;
			if (available + fuelAdded * per < n * cookTicks / 2) {
				result.addProperty("warning", "fuel is only enough for part of it");
			}
		}
		int moved = move(inv, input, n, IN);
		java.util.Map<Item, Integer> put = new java.util.LinkedHashMap<>();
		put.put(input, moved);
		if (fuel != null && fuelAdded > 0) {
			put.merge(fuel, fuelAdded, Integer::sum);
		}
		agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.deposited", AgentView.items(put),
				level.getBlockState(pos).getBlock().getName()));
		agent.lookAt(pos);
		agent.swing(InteractionHand.MAIN_HAND);
		expected = f.getItem(IN).getCount() * result1.getCount();
		result.addProperty("input", Inventories.id(input));
		result.addProperty("inserted", moved);
		result.addProperty("output", Inventories.id(output));
		if (fuel != null) {
			result.addProperty("fuel", Inventories.id(fuel));
			result.addProperty("fuelAdded", fuelAdded);
		}
		result.addProperty("seconds", f.getItem(IN).getCount() * cookTicks / 20);
	}

	/** Ticks of fuel still burning. */
	private int burnLeft() {
		return furnace.saveWithoutMetadata(agent.serverLevel().registryAccess()).getShort("BurnTime");
	}

	/**
	 * While waiting: when the fuel slot is empty, what burns is about to run out and input is left,
	 * put in more fuel from the inventory (the estimate can be short, e.g. after someone took some).
	 */
	private void topUpFuel() {
		ItemStack in = furnace.getItem(IN);
		if (in.isEmpty() || !furnace.getItem(FUEL).isEmpty() || burnLeft() > 20) {
			return;
		}
		Map<Item, Integer> fuels = AbstractFurnaceBlockEntity.getFuel();
		Item fuel = fuelUsed != null && Inventories.count(agent.getInventory(), fuelUsed) > 0 ? fuelUsed : chooseFuel(fuels);
		if (fuel == null) {
			return;
		}
		int per = fuels.get(fuel);
		int want = Math.max(1, (in.getCount() * cookTicks + per - 1) / per);
		int n = move(agent.getInventory(), fuel, Math.min(want, fuel.getDefaultMaxStackSize()), FUEL);
		if (n > 0) {
			fuelUsed = fuel;
			fuelAdded += n;
			result.addProperty("fuel", Inventories.id(fuel));
			result.addProperty("fuelAdded", fuelAdded);
			result.remove("warning");
			agent.event("added " + n + " " + Inventories.id(fuel) + " to the furnace");
		}
	}

	/** Moves up to {@code n} of {@code item} from the inventory into a furnace slot; returns how many. */
	private int move(Inventory inv, Item item, int n, int slot) {
		int moved = 0;
		for (int i = 0; i < inv.items.size() && moved < n; i++) {
			ItemStack s = inv.items.get(i);
			if (!s.is(item)) {
				continue;
			}
			int k = Math.min(n - moved, s.getCount());
			ItemStack target = furnace.getItem(slot);
			if (target.isEmpty()) {
				furnace.setItem(slot, s.split(k));
			} else {
				target.grow(k);
				s.shrink(k);
			}
			moved += k;
		}
		furnace.setChanged();
		return moved;
	}

	@Nullable
	private Item chooseFuel(Map<Item, Integer> fuels) {
		Inventory inv = agent.getInventory();
		Item best = null;
		int bestScore = 0;
		for (ItemStack s : inv.items) {
			Integer per = fuels.get(s.getItem());
			if (per == null || s.is(input) || s.isDamageableItem() || s.is(Items.LAVA_BUCKET)) {
				continue;
			}
			// Prefer real fuel (coal) over burning building materials; then burn time.
			int score = per * (s.is(Items.COAL) || s.is(Items.CHARCOAL) || s.is(Items.COAL_BLOCK) ? 10 : 1);
			if (score > bestScore) {
				bestScore = score;
				best = s.getItem();
			}
		}
		return best;
	}

	private void takeOutput() {
		ItemStack out = furnace.getItem(OUT);
		if (out.isEmpty()) {
			return;
		}
		boolean expectedItem = out.is(output);
		int before = out.getCount();
		Item outItem = out.getItem();
		agent.getInventory().add(out);
		int n = before - out.getCount();
		if (out.isEmpty()) {
			furnace.setItem(OUT, ItemStack.EMPTY);
		}
		if (n > 0) {
			agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.withdrew", AgentView.items(outItem, n),
					agent.serverLevel().getBlockState(pos).getBlock().getName()));
			furnace.awardUsedRecipesAndPopExperience(agent);
			furnace.setChanged();
			if (expectedItem) {
				taken += n;
			}
		}
	}
}
