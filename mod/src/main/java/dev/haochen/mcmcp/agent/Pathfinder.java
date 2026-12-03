package dev.haochen.mcmcp.agent;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * A* over feet positions. Moves: walk to a horizontal neighbour, step up one block (jump), drop
 * down up to 4 blocks, and, when digging is allowed, the same moves through breakable blocks
 * plus digging straight down. Digging costs the block's real break time with the agent's best
 * tool. Never digs next to fluids, under falling blocks, into block entities or very hard blocks;
 * avoids water, lava, fire and other hazards. Only loaded chunks are searched. Server thread.
 */
public final class Pathfinder {
	/** What the agent is trying to reach. */
	public interface Goal {
		boolean reached(BlockPos feet);

		/** Admissible-ish estimate of the remaining cost. */
		double estimate(BlockPos feet);
	}

	/** A waypoint and the blocks to break before moving into it. */
	public record Step(BlockPos feet, List<BlockPos> dig) {
	}

	public static final int MAX_NODES = 30_000;
	public static final int MAX_RANGE = 96;
	/** Falls of up to 3 blocks are free; longer ones cost health, so allow them only when healthy. */
	private final int maxDrop;
	/** Weighted A*: finds a good path much faster when digging makes most moves expensive. */
	private static final double HEURISTIC_WEIGHT = 1.5;
	/** Blocks that take longer than this to break (with the best tool) are treated as walls. */
	private static final int MAX_BREAK_TICKS = 100;
	private static final double TICKS_PER_COST = 5; // walking one block takes ~5 ticks

	private record Node(long pos, double f) {
	}

	private final ServerLevel level;
	private final AgentPlayer agent;
	private final boolean dig;

	/** Closest position reached by the last search, when it did not reach the goal. */
	private BlockPos closest;
	private boolean partial;

	public Pathfinder(AgentPlayer agent, boolean dig) {
		this.level = agent.serverLevel();
		this.agent = agent;
		this.dig = dig;
		// 20 health: 8 blocks (5 damage); 10 health: 4 blocks (1 damage); low health: 3 (none).
		this.maxDrop = 3 + Math.max(0, Math.min(5, (int) ((agent.getHealth() - 6) / 2.5f)));
	}

	/** True if the last {@link #find} returned a path towards, not to, the goal. */
	public boolean partial() {
		return partial;
	}

	/** Where the last failed or partial search got closest to the goal. */
	public BlockPos closest() {
		return closest;
	}

	public int maxDrop() {
		return maxDrop;
	}

	/** Doors and fence gates that the agent opens by hand instead of breaking. */
	public static boolean openable(BlockState state) {
		return state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand()
				|| state.getBlock() instanceof FenceGateBlock;
	}

	/** Blocks a player would use rather than break: never dug through. */
	private static boolean functional(BlockState state) {
		return state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock
				|| state.getBlock() instanceof TrapDoorBlock || state.getBlock() instanceof BedBlock
				|| state.getBlock() instanceof net.minecraft.world.level.block.CraftingTableBlock;
	}

	public static Goal near(BlockPos target, double range) {
		return new Goal() {
			@Override
			public boolean reached(BlockPos feet) {
				return feet.distSqr(target) <= range * range;
			}

			@Override
			public double estimate(BlockPos feet) {
				return Math.max(0, Math.sqrt(feet.distSqr(target)) - range);
			}
		};
	}

	/** Standing somewhere the eyes are within {@code reach} of the block's centre, not inside it. */
	public static Goal withinReach(BlockPos block, double reach) {
		return new Goal() {
			@Override
			public boolean reached(BlockPos feet) {
				if (feet.equals(block) || feet.above().equals(block)) {
					return false;
				}
				double dx = feet.getX() + 0.5 - (block.getX() + 0.5);
				double dy = feet.getY() + 1.62 - (block.getY() + 0.5);
				double dz = feet.getZ() + 0.5 - (block.getZ() + 0.5);
				return dx * dx + dy * dy + dz * dz <= reach * reach;
			}

			@Override
			public double estimate(BlockPos feet) {
				return Math.max(0, Math.sqrt(feet.distSqr(block)) - reach);
			}
		};
	}

	/**
	 * Returns the steps after {@code start} up to a position satisfying the goal. If the search
	 * runs out before reaching it, returns the path to the explored position closest to the goal
	 * when that is clearly closer than the start ({@link #partial()}), else null.
	 */
	public List<Step> find(BlockPos start, Goal goal) {
		partial = false;
		closest = start;
		if (goal.reached(start)) {
			return List.of();
		}
		long best = start.asLong();
		double bestH = goal.estimate(start);
		PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.f, b.f));
		Long2DoubleOpenHashMap g = new Long2DoubleOpenHashMap();
		g.defaultReturnValue(Double.MAX_VALUE);
		Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
		Long2ObjectOpenHashMap<List<BlockPos>> digFor = new Long2ObjectOpenHashMap<>();
		LongOpenHashSet closed = new LongOpenHashSet();
		long s = start.asLong();
		g.put(s, 0);
		open.add(new Node(s, goal.estimate(start)));
		int expanded = 0;
		List<Edge> edges = new ArrayList<>(12);
		while (!open.isEmpty() && expanded < MAX_NODES) {
			Node node = open.poll();
			if (!closed.add(node.pos)) {
				continue;
			}
			expanded++;
			BlockPos cur = BlockPos.of(node.pos);
			if (goal.reached(cur)) {
				return reconstruct(cameFrom, digFor, s, node.pos);
			}
			double h = goal.estimate(cur);
			if (h < bestH - 1e-6) {
				bestH = h;
				best = node.pos;
			}
			edges.clear();
			neighbours(cur, start, edges);
			for (Edge e : edges) {
				long key = e.to.asLong();
				double tentative = g.get(node.pos) + e.cost;
				if (tentative < g.get(key)) {
					g.put(key, tentative);
					cameFrom.put(key, node.pos);
					digFor.put(key, e.dig);
					open.add(new Node(key, tentative + HEURISTIC_WEIGHT * goal.estimate(e.to)));
				}
			}
		}
		closest = BlockPos.of(best);
		if (best != s && bestH < goal.estimate(start) - 2) {
			partial = true;
			return reconstruct(cameFrom, digFor, s, best);
		}
		return null;
	}

	private record Edge(BlockPos to, double cost, List<BlockPos> dig) {
	}

	private void neighbours(BlockPos cur, BlockPos start, List<Edge> out) {
		for (Direction dir : Direction.Plane.HORIZONTAL) {
			BlockPos side = cur.relative(dir);
			if (Math.abs(side.getX() - start.getX()) > MAX_RANGE || Math.abs(side.getZ() - start.getZ()) > MAX_RANGE) {
				continue;
			}
			// Walk (tunnel if digging), wade through shallow water or swim on the surface.
			boolean swim = waterSurface(side);
			if ((solidGround(side.below()) || swim) && dry(side.above())) {
				List<BlockPos> d = clear(side, side.above());
				if (d != null) {
					out.add(new Edge(side, 1 + cost(d) + (wet(side) ? (swim ? 3 : 1) : 0), d));
				}
			}
			// Step up one block (dig out the headroom if needed).
			BlockPos up = side.above();
			if (solidGround(side) && dry(up.above())) {
				List<BlockPos> d = clear(cur.above(2), up, up.above());
				if (d != null) {
					out.add(new Edge(up, 2 + cost(d), d));
				}
			}
			// Drop down (only through open air).
			if (passable(side) && passable(side.above())) {
				for (int k = 1; k <= maxDrop; k++) {
					BlockPos down = side.below(k);
					if (standable(down)) {
						out.add(new Edge(down, 1 + 0.5 * k + Math.max(0, k - 3) * 3, List.of()));
						break;
					}
					if (!passable(down)) {
						break;
					}
				}
			}
		}
		// Dig straight down (out of pits, towards ores), landing on what is below, or falling
		// into an open space underneath if the drop is survivable.
		BlockPos below = cur.below();
		if (dig || level.getBlockState(below).is(BlockTags.LEAVES)) {
			BlockPos down = below;
			if (breakTicks(down) >= 0) {
				List<BlockPos> d = List.of(down);
				if (solidGround(down.below())) {
					out.add(new Edge(down, 1 + cost(d), d));
				} else {
					for (int k = 1; k <= maxDrop; k++) {
						BlockPos land = down.below(k);
						if (!passable(land)) {
							break;
						}
						if (solidGround(land.below())) {
							out.add(new Edge(land, 1 + cost(d) + 0.5 * k + Math.max(0, k - 3) * 3, d));
							break;
						}
					}
				}
			}
		}
	}

	/** The blocks to break so that all positions are passable, or null if impossible. */
	private List<BlockPos> clear(BlockPos... positions) {
		List<BlockPos> d = null;
		for (BlockPos p : positions) {
			if (passable(p)) {
				continue;
			}
			// Leaves are pushed through like a player would, even without digging.
			if (!(dig || level.getBlockState(p).is(BlockTags.LEAVES)) || breakTicks(p) < 0) {
				return null;
			}
			if (d == null) {
				d = new ArrayList<>(3);
			}
			d.add(p);
		}
		return d == null ? List.of() : d;
	}

	private double cost(List<BlockPos> blocks) {
		double c = 0;
		for (BlockPos p : blocks) {
			c += breakTicks(p) / TICKS_PER_COST + 1;
		}
		return c;
	}

	/** Ticks to break with the best inventory tool, or -1 if the agent should not dig it. */
	public int breakTicks(BlockPos pos) {
		if (!level.hasChunkAt(pos)) {
			return -1;
		}
		BlockState state = level.getBlockState(pos);
		if (state.isAir() || !state.getFluidState().isEmpty() || hazard(state) || state.hasBlockEntity() || functional(state)
				|| state.getBlock() instanceof FallingBlock || state.is(Blocks.BEDROCK)) {
			return -1;
		}
		float hardness = state.getDestroySpeed(level, pos);
		if (hardness < 0) {
			return -1;
		}
		for (Direction d : Direction.values()) {
			if (!level.getFluidState(pos.relative(d)).isEmpty()) {
				return -1; // would let water or lava in
			}
		}
		if (state.getBlock() instanceof FallingBlock || level.getBlockState(pos.above()).getBlock() instanceof FallingBlock) {
			return -1;
		}
		if (hardness == 0) {
			return 1;
		}
		float speed = 1;
		boolean harvest = !state.requiresCorrectToolForDrops();
		for (ItemStack s : agent.getInventory().items) {
			speed = Math.max(speed, s.getDestroySpeed(state));
			harvest |= s.isCorrectToolForDrops(state);
		}
		int ticks = (int) Math.ceil(hardness * (harvest ? 30 : 100) / speed);
		return ticks > MAX_BREAK_TICKS ? -1 : ticks;
	}

	private static List<Step> reconstruct(Long2LongOpenHashMap cameFrom, Long2ObjectOpenHashMap<List<BlockPos>> digFor,
										  long start, long end) {
		List<Step> path = new ArrayList<>();
		for (long p = end; p != start; p = cameFrom.get(p)) {
			path.add(new Step(BlockPos.of(p), digFor.get(p)));
		}
		Collections.reverse(path);
		return path;
	}

	/** Feet and head fit, head out of water, and there is solid ground below (or water to swim in). */
	public boolean standable(BlockPos feet) {
		return passable(feet) && passable(feet.above()) && dry(feet.above()) && (solidGround(feet.below()) || waterSurface(feet));
	}

	/** The body fits: no collision (or a door to open), no hazard; water is fine (wading, swimming), lava is not. */
	public boolean passable(BlockPos pos) {
		if (!level.hasChunkAt(pos)) {
			return false;
		}
		BlockState state = level.getBlockState(pos);
		if (!state.getFluidState().isEmpty() && !state.getFluidState().is(net.minecraft.tags.FluidTags.WATER) || hazard(state)) {
			return false;
		}
		return state.getCollisionShape(level, pos).isEmpty() || openable(state);
	}

	private boolean wet(BlockPos pos) {
		return level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER);
	}

	/** No water here (the head must stay above water: the agent cannot dive). */
	private boolean dry(BlockPos pos) {
		return !wet(pos);
	}

	/** Water at the feet with air above: the agent floats here, swimming. */
	private boolean waterSurface(BlockPos feet) {
		return wet(feet) && wet(feet.below()) && level.getBlockState(feet.above()).isAir();
	}

	private boolean solidGround(BlockPos pos) {
		if (!level.hasChunkAt(pos)) {
			return false;
		}
		return ground(level, pos);
	}

	/**
	 * Something to stand on: a full top face of the collision shape. Not "sturdy" (support for
	 * torches): leaves are not sturdy but players walk on them.
	 */
	static boolean ground(ServerLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return !hazard(state) && net.minecraft.world.level.block.Block.isFaceFull(state.getCollisionShape(level, pos), Direction.UP);
	}

	static boolean hazard(BlockState state) {
		return state.is(BlockTags.FIRE) || state.is(Blocks.LAVA) || state.is(Blocks.MAGMA_BLOCK)
				|| state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.COBWEB)
				|| state.is(Blocks.POWDER_SNOW) || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
				|| state.is(Blocks.WITHER_ROSE) || state.is(Blocks.POINTED_DRIPSTONE);
	}
}
