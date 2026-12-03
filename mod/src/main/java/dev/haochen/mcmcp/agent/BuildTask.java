package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.jobs.PlaceJob.Placement;
import dev.haochen.mcmcp.world.BlockList;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds a blueprint by hand: bottom-up, one block at a time, walking within reach, mining
 * whatever is in the way and placing from the inventory. Blueprint air is skipped. Blocks that
 * have nothing to place against yet are retried once at the end. Options: {@code clearAir} first
 * mines whatever is where the blueprint has air (terrain bumps inside a house), top-down;
 * {@code fillBelow} fills the gap under the blueprint's lowest blocks down to the ground (a
 * foundation on a slope). Two-block blocks (beds, doors) are placed whole from one half.
 */
public final class BuildTask extends AgentTask {
	private static final int MAX_ERRORS = 20;

	/** Build options. */
	public static final class Options {
		public boolean clearAir;
		@Nullable
		public BlockState fillBelow;
		public int fillDepth = 8;
	}

	private final Deque<Placement> todo = new ArrayDeque<>();
	private final Deque<BlockPos> clear = new ArrayDeque<>();
	private final List<Placement> deferred = new ArrayList<>();
	private final JsonArray errors = new JsonArray();
	private boolean retried;
	private AgentTask child;
	private Placement current;
	private int placed, skipped, cleared, foundation, errorCount;
	private boolean clearing;

	public BuildTask(AgentPlayer agent, BlockList blocks) {
		this(agent, blocks, new Options());
	}

	public BuildTask(AgentPlayer agent, BlockList blocks, Options options) {
		super(agent);
		List<Placement> list = plan(agent, blocks, options);
		foundation = (int) list.stream().filter(p -> blocks.get(p.pos().asLong()) == null).count();
		list.sort(Comparator.comparingInt((Placement p) -> p.pos().getY())
				.thenComparingInt(p -> p.pos().getZ()).thenComparingInt(p -> p.pos().getX()));
		todo.addAll(list);
		if (options.clearAir) {
			var level = agent.serverLevel();
			List<BlockPos> c = new ArrayList<>();
			for (Iterator<Placement> it = blocks.placements(); it.hasNext(); ) {
				Placement p = it.next();
				BlockState w = level.getBlockState(p.pos());
				if (p.state().isAir() && !w.isAir() && !w.getFluidState().isSource() && !(w.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock)) {
					c.add(p.pos().immutable());
				}
			}
			c.sort(Comparator.comparingInt((BlockPos b) -> -b.getY()).thenComparingInt(BlockPos::getZ).thenComparingInt(BlockPos::getX));
			clear.addAll(c);
		}
	}

	/**
	 * The blocks to place: the blueprint's non-air blocks (without the second halves of beds and
	 * doors whose first half is in it too) plus the foundation for {@code fillBelow}.
	 */
	static List<Placement> plan(AgentPlayer agent, BlockList blocks, Options options) {
		List<Placement> list = new ArrayList<>();
		Map<Long, Integer> lowest = new HashMap<>();
		for (Iterator<Placement> it = blocks.placements(); it.hasNext(); ) {
			Placement p = it.next();
			if (p.state().isAir()) {
				continue;
			}
			lowest.merge(column(p.pos()), p.pos().getY(), Math::min);
			BlockPos primary = PlaceTask.primaryOf(p.pos(), p.state());
			BlockState inBlueprint = primary == null ? null : blocks.get(primary.asLong());
			if (inBlueprint != null && inBlueprint.getBlock() == p.state().getBlock()) {
				continue; // placed together with its other half
			}
			list.add(p);
		}
		if (options.fillBelow != null) {
			var level = agent.serverLevel();
			Set<Long> added = new HashSet<>();
			lowest.forEach((col, y) -> {
				BlockPos top = BlockPos.of(col).atY(y);
				for (int d = 1; d <= options.fillDepth; d++) {
					BlockPos b = top.below(d);
					BlockState w = level.getBlockState(b);
					if (blocks.get(b.asLong()) != null || !w.canBeReplaced() || !added.add(b.asLong())) {
						break;
					}
					list.add(new Placement(b, options.fillBelow));
				}
			});
		}
		return list;
	}

	private static long column(BlockPos p) {
		return BlockPos.asLong(p.getX(), 0, p.getZ());
	}

	/** Items needed for the non-air blocks that differ from the world, minus what the agent has. */
	public static Map<Item, Integer> missingMaterials(AgentPlayer agent, BlockList blocks) {
		return missingMaterials(agent, blocks, new Options());
	}

	public static Map<Item, Integer> missingMaterials(AgentPlayer agent, BlockList blocks, Options options) {
		Map<Item, Integer> need = new LinkedHashMap<>();
		var level = agent.serverLevel();
		for (Placement p : plan(agent, blocks, options)) {
			if (level.getBlockState(p.pos()) == p.state()) {
				continue;
			}
			Item item = p.state().getBlock().asItem();
			need.merge(item, 1, Integer::sum);
		}
		Map<Item, Integer> missing = new LinkedHashMap<>();
		need.forEach((item, n) -> {
			int have = item == Items.AIR ? 0 : Inventories.count(agent.getInventory(), item);
			if (have < n) {
				missing.put(item, n - have);
			}
		});
		return missing;
	}

	@Override
	public Status tick() {
		if (child != null) {
			try {
				if (child.tick() == Status.RUNNING) {
					return Status.RUNNING;
				}
				if (clearing) {
					cleared++;
				} else if (child instanceof PlaceTask) {
					placed++;
				} else {
					todo.addFirst(current); // obstacle mined; now place
				}
			} catch (AgentTask.Failure f) {
				error(current, f.getMessage());
			}
			child = null;
			clearing = false;
		}
		while (!clear.isEmpty()) {
			BlockPos c = clear.pollFirst();
			BlockState w = agent.serverLevel().getBlockState(c);
			if (!w.isAir() && w.getFluidState().isEmpty()) {
				clearing = true;
				current = new Placement(c, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
				child = new MineTask(agent, c, true);
				return Status.RUNNING;
			}
		}
		if (todo.isEmpty()) {
			if (!deferred.isEmpty() && !retried) {
				retried = true;
				todo.addAll(deferred);
				deferred.clear();
			} else {
				for (Placement p : deferred) {
					error(p, "nothing to place against");
				}
				deferred.clear();
				result.addProperty("placed", placed);
				result.addProperty("alreadyThere", skipped);
				if (cleared > 0) {
					result.addProperty("cleared", cleared);
				}
				if (foundation > 0) {
					result.addProperty("foundationBlocks", foundation);
				}
				if (!errors.isEmpty()) {
					result.add("errors", errors);
				}
				return Status.DONE;
			}
		}
		current = todo.pollFirst();
		BlockPos pos = current.pos();
		BlockState state = current.state();
		BlockState existing = agent.serverLevel().getBlockState(pos);
		if (existing == state) {
			skipped++;
			return Status.RUNNING;
		}
		if (state.getBlock().asItem() == Items.AIR) {
			error(current, "no item places " + state.getBlock());
			return Status.RUNNING;
		}
		if (!existing.canBeReplaced()) {
			child = new MineTask(agent, pos, true);
			return Status.RUNNING;
		}
		BlockPos other = PlaceTask.companion(pos, state);
		if (other != null && !agent.serverLevel().getBlockState(other).canBeReplaced()) {
			child = new MineTask(agent, other, true); // then current is retried
			return Status.RUNNING;
		}
		String problem = PlaceTask.problem(agent, pos, state);
		if (problem != null && problem.startsWith("nothing to place against") && !retried) {
			deferred.add(current);
			return Status.RUNNING;
		}
		child = new PlaceTask(agent, pos, state);
		return Status.RUNNING;
	}

	private void error(Placement p, String message) {
		if (errors.size() < 10) {
			JsonObject e = new JsonObject();
			e.add("pos", dev.haochen.mcmcp.api.Json.blockPos(p.pos()));
			e.addProperty("error", message);
			errors.add(e);
		}
		if (++errorCount >= MAX_ERRORS) {
			throw new Failure("too many blocks could not be placed; first: " + errors.get(0));
		}
	}

	@Override
	public void abort() {
		if (child != null) {
			child.abort();
		}
		super.abort();
	}
}
