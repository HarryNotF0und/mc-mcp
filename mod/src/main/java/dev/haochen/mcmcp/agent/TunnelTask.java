package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Digs a straight 1x2 tunnel, or a staircase down or up, step by step like a player: breaks the
 * blocks of the next step with the best tool, fills holes in the floor with cobblestone-like
 * blocks from the inventory, walks in. Stops (without failing) before opening into water, lava
 * or a drop it cannot fill, and reports the ores it saw in the walls. With {@code mineOres} it
 * also mines the ores next to the tunnel (walls, ceiling, floor ahead; also when walking back
 * through a tunnel already dug), following a vein while it stays within reach, and picks up the
 * drops; ores next to water or lava, or needing a better pickaxe, are left and reported.
 */
public final class TunnelTask extends AgentTask {
	public enum Mode { LEVEL, DOWN, UP }

	private static final Item[] FILLERS = {Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT, Items.NETHERRACK,
			Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF, Items.STONE, Items.DEEPSLATE};

	private final Direction dir;
	private final int length;
	private final Mode mode;
	private final boolean fill;
	private final boolean mineOres;
	private final Deque<BlockPos> oreQueue = new ArrayDeque<>();
	private final java.util.Set<Long> oreVisited = new java.util.HashSet<>();
	private final Map<Long, String> oreLeft = new LinkedHashMap<>();
	private final Map<String, Integer> oresMined = new LinkedHashMap<>();
	private boolean oresScanned, collectPending;
	private Miner oreMiner;
	private CollectTask collect;
	private final Map<Long, String> ores = new LinkedHashMap<>();
	private final Deque<BlockPos> toBreak = new ArrayDeque<>();
	private BlockPos next;
	private Miner miner;
	private GotoTask walk;
	private int steps, dug, filled, retries, walkRetries;

	public TunnelTask(AgentPlayer agent, Direction dir, int length, Mode mode, boolean fill) {
		this(agent, dir, length, mode, fill, true);
	}

	public TunnelTask(AgentPlayer agent, Direction dir, int length, Mode mode, boolean fill, boolean mineOres) {
		super(agent);
		this.mineOres = mineOres;
		this.dir = dir;
		this.length = length;
		this.mode = mode;
		this.fill = fill;
	}

	@Override
	public Status tick() {
		var level = agent.serverLevel();
		if (walk != null) {
			try {
				if (walk.tick() == Status.RUNNING) {
					return Status.RUNNING;
				}
			} catch (Failure f) {
				// Snagged on a block edge in the narrow tunnel: back to the cell centre and try again.
				if (++walkRetries > 3) {
					return finish("could not walk into " + next.toShortString() + ": " + f.getMessage());
				}
				agent.stop();
				walk = new GotoTask(agent, Pathfinder.near(next, 0.5), next.toShortString(), false);
				return Status.RUNNING;
			}
			walkRetries = 0;
			walk = null;
			next = null;
			steps++;
		}
		if (next == null) {
			if (steps >= length) {
				return finish(null);
			}
			BlockPos f = agent.blockPosition();
			next = switch (mode) {
				case LEVEL -> f.relative(dir);
				case DOWN -> f.relative(dir).below();
				case UP -> f.relative(dir).above();
			};
			List<BlockPos> cells = switch (mode) {
				case LEVEL -> List.of(next, next.above());
				case DOWN -> List.of(next.above(2), next.above(), next);
				case UP -> List.of(f.above(2), next.above(), next);
			};
			for (BlockPos c : cells) {
				String danger = danger(c);
				if (danger != null) {
					return finish(danger);
				}
			}
			toBreak.clear();
			toBreak.addAll(cells);
			retries = 0;
			oresScanned = false;
		}
		// Break the cells of this step (again if gravel or sand falls in).
		while (!toBreak.isEmpty()) {
			BlockPos c = toBreak.peekFirst();
			BlockState s = level.getBlockState(c);
			if (s.getCollisionShape(level, c).isEmpty() && s.getFluidState().isEmpty() || Pathfinder.openable(s)) {
				toBreak.pollFirst();
				miner = null;
				continue;
			}
			if (s.getDestroySpeed(level, c) < 0) {
				return finish(Blocks.id(s) + " at " + c.toShortString() + " cannot be broken");
			}
			if (miner == null || !miner.pos().equals(c)) {
				if (++retries > 24) {
					return finish("blocks keep falling into " + c.toShortString());
				}
				noteOres(c);
				Inventories.holdBestTool(agent, s);
				miner = new Miner(c);
			}
			agent.stop();
			if (miner.tick(agent)) {
				miner = null;
				dug++;
				if (isOre(s)) {
					oresMined.merge(Blocks.id(s), 1, Integer::sum);
				}
			}
			return Status.RUNNING;
		}
		// Ores next to this step (and their veins): mine them while they are within reach.
		if (mineOres) {
			if (!oresScanned) {
				oresScanned = true;
				BlockPos f = agent.blockPosition();
				// Everything around the body now and after the step (an up staircase also opens f + 2).
				for (BlockPos c : List.of(f, f.above(), f.above(2), next, next.above(), next.above(2))) {
					for (Direction d : Direction.values()) {
						offerOre(c.relative(d));
					}
				}
			}
			while (!oreQueue.isEmpty()) {
				BlockPos o = oreQueue.peekFirst();
				BlockState s = level.getBlockState(o);
				if (!isOre(s)) {
					oreQueue.pollFirst();
					oreMiner = null;
					continue;
				}
				if (oreMiner == null || !oreMiner.pos().equals(o)) {
					Inventories.holdBestTool(agent, s);
					oreMiner = new Miner(o);
				}
				agent.stop();
				if (oreMiner.tick(agent)) {
					oreMiner = null;
					oreQueue.pollFirst();
					dug++;
					oresMined.merge(Blocks.id(s), 1, Integer::sum);
					collectPending = true;
					for (Direction d : Direction.values()) {
						offerOre(o.relative(d)); // the rest of the vein
					}
				}
				return Status.RUNNING;
			}
			if (collectPending) {
				collectPending = false;
				collect = new CollectTask(agent, 4, new java.util.HashSet<>(), false);
			}
			if (collect != null) {
				try {
					if (collect.tick() == Status.RUNNING) {
						return Status.RUNNING;
					}
				} catch (Failure ignored) {
					// Drops it cannot reach stay; the tunnel goes on.
				}
				collect = null;
			}
		}
		// Something to stand on.
		BlockPos floor = next.below();
		BlockState fs = level.getBlockState(floor);
		if (Pathfinder.hazard(fs)) {
			return finish(Blocks.id(fs) + " in the floor at " + floor.toShortString());
		}
		if (!Pathfinder.ground(level, floor)) {
			String danger = danger(floor);
			if (danger != null) {
				return finish(danger);
			}
			Item filler = filler();
			if (!fill || filler == null || !fs.canBeReplaced()) {
				return finish("a hole in the floor at " + floor.toShortString()
						+ (fill ? " and nothing to fill it with (cobblestone, dirt...)" : ""));
			}
			try {
				PlaceTask.place(agent, floor, ((BlockItem) filler).getBlock().defaultBlockState());
			} catch (Failure e) {
				return finish("a hole in the floor at " + floor.toShortString() + " that could not be filled: " + e.getMessage());
			}
			filled++;
			return Status.RUNNING;
		}
		for (Direction d : Direction.values()) {
			noteOres(next.relative(d));
			noteOres(next.above().relative(d));
		}
		walk = new GotoTask(agent, Pathfinder.near(next, 0.5), next.toShortString(), false);
		return Status.RUNNING;
	}

	/** Water, lava or a fluid next to a cell about to be opened (it would flood the tunnel). */
	@Nullable
	private String danger(BlockPos cell) {
		var level = agent.serverLevel();
		if (!level.getFluidState(cell).isEmpty()) {
			return fluid(cell) + " at " + cell.toShortString() + "; not digging into it";
		}
		for (Direction d : Direction.values()) {
			BlockPos n = cell.relative(d);
			if (!level.getFluidState(n).isEmpty()) {
				return fluid(n) + " at " + n.toShortString() + " (next to the tunnel at " + cell.toShortString()
						+ "); not opening into it (block it, or go around)";
			}
		}
		return null;
	}

	private String fluid(BlockPos p) {
		return agent.serverLevel().getFluidState(p).is(net.minecraft.tags.FluidTags.LAVA) ? "lava" : "water";
	}

	@Nullable
	private Item filler() {
		for (Item i : FILLERS) {
			if (Inventories.count(agent.getInventory(), i) > 0) {
				return i;
			}
		}
		return null;
	}

	private static boolean isOre(BlockState s) {
		String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
		return path.endsWith("_ore") || path.equals("ancient_debris");
	}

	/** Queues an ore to mine, or notes why it is left (fluid next to it, tool, reach, under the feet). */
	private void offerOre(BlockPos o) {
		var level = agent.serverLevel();
		BlockState s = level.getBlockState(o);
		if (!isOre(s) || !oreVisited.add(o.asLong())) {
			return;
		}
		noteOres(o);
		String why = null;
		if (o.equals(agent.blockPosition().below())) {
			why = "it stands on it";
		} else if (danger(o) != null) {
			why = "next to " + (danger(o).startsWith("lava") ? "lava" : "water or lava");
		} else if (s.requiresCorrectToolForDrops() && agent.getInventory().items.stream().noneMatch(t -> t.isCorrectToolForDrops(s))) {
			why = "needs a better pickaxe";
		} else if (agent.getEyePosition().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(o)) > MineTask.REACH - 0.3) {
			why = "out of reach";
		}
		if (why != null) {
			if (why.equals("out of reach")) {
				oreVisited.remove(o.asLong()); // maybe from a later step
			}
			oreLeft.put(o.asLong(), why);
		} else {
			oreLeft.remove(o.asLong());
			oreQueue.addLast(o.immutable());
		}
	}

	private void noteOres(BlockPos p) {
		BlockState s = agent.serverLevel().getBlockState(p);
		String path = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
		if (path.endsWith("_ore") || path.equals("ancient_debris")) {
			ores.putIfAbsent(p.asLong(), Blocks.id(s));
		}
	}

	private Status finish(@Nullable String stopped) {
		agent.stop();
		result.addProperty("steps", steps);
		result.addProperty("blocksDug", dug);
		if (filled > 0) {
			result.addProperty("floorFilled", filled);
		}
		result.add("pos", Json.blockPos(agent.blockPosition()));
		if (stopped != null) {
			result.addProperty("stopped", stopped);
		}
		JsonArray o = new JsonArray();
		ores.forEach((pos, id) -> {
			if (!agent.serverLevel().getBlockState(BlockPos.of(pos)).isAir()) {
				JsonObject e = new JsonObject();
				e.addProperty("block", id);
				e.add("pos", Json.blockPos(BlockPos.of(pos)));
				if (oreLeft.containsKey(pos)) {
					e.addProperty("left", oreLeft.get(pos));
				}
				o.add(e);
			}
		});
		result.add("oresSeen", o);
		if (!oresMined.isEmpty()) {
			JsonObject m = new JsonObject();
			oresMined.forEach(m::addProperty);
			result.add("oresMined", m);
		}
		return Status.DONE;
	}
}
