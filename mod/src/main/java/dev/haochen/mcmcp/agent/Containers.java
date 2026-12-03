package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Block containers (chests incl. double chests, barrels, shulker boxes, furnaces, hoppers...). */
public final class Containers {
	private Containers() {
	}

	@Nullable
	public static Container at(ServerLevel level, BlockPos pos) {
		BlockState s = level.getBlockState(pos);
		if (s.getBlock() instanceof ChestBlock chest) {
			Container c = ChestBlock.getContainer(chest, s, level, pos, true);
			if (c != null) {
				return c;
			}
		}
		BlockEntity be = level.getBlockEntity(pos);
		return be instanceof Container c ? c : null;
	}

	/** Puts as much of {@code stack} as fits (merging first); {@code stack} keeps the remainder. Returns how many moved. */
	public static int insert(Container c, ItemStack stack) {
		int before = stack.getCount();
		int[] order = new int[c.getContainerSize()];
		for (int i = 0; i < order.length; i++) {
			order[i] = i;
		}
		if (c instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) {
			// Fuel goes in the fuel slot (also while the furnace burns), everything else to be cooked.
			order = net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.isFuel(stack) ? new int[]{1, 0} : new int[]{0};
		}
		for (int pass = 0; pass < 2 && !stack.isEmpty(); pass++) {
			for (int i : order) {
				if (stack.isEmpty()) {
					break;
				}
				if (!c.canPlaceItem(i, stack)) {
					continue;
				}
				ItemStack slot = c.getItem(i);
				int limit = c.getMaxStackSize(stack);
				if (pass == 0 && !slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack)) {
					int n = Math.min(stack.getCount(), limit - slot.getCount());
					if (n > 0) {
						slot.grow(n);
						stack.shrink(n);
					}
				} else if (pass == 1 && slot.isEmpty()) {
					c.setItem(i, stack.split(Math.min(stack.getCount(), limit)));
				}
			}
		}
		c.setChanged();
		return before - stack.getCount();
	}

	public static JsonArray contents(Container c) {
		JsonArray a = new JsonArray();
		for (int i = 0; i < c.getContainerSize(); i++) {
			ItemStack s = c.getItem(i);
			if (!s.isEmpty()) {
				JsonObject o = new JsonObject();
				o.addProperty("slot", i);
				o.addProperty("item", Inventories.id(s.getItem()));
				o.addProperty("count", s.getCount());
				a.add(o);
			}
		}
		return a;
	}
}
