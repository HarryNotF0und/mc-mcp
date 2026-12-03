package dev.haochen.mcmcp.agent;

import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Walks within reach and places one block from the inventory, consuming the item. Like a player,
 * it needs a replaceable target (air, grass, water...), a neighbouring block to place against,
 * and the block must be able to survive there; the exact requested state is placed. Two-block
 * blocks (beds, doors, tall plants) are placed whole from their foot / lower half, like a player
 * does; a standing torch that cannot stand there goes on a neighbouring wall instead.
 */
public final class PlaceTask extends AgentTask {
	private final BlockPos pos;
	private final BlockState state;
	private final Item item;
	private GotoTask approach;

	public PlaceTask(AgentPlayer agent, BlockPos pos, BlockState state) {
		super(agent);
		BlockPos primary = primaryOf(pos, state);
		if (primary != null) {
			state = primaryState(state);
			pos = primary;
		}
		this.pos = pos.immutable();
		this.state = adapt(agent.serverLevel(), this.pos, state);
		this.item = state.getBlock().asItem();
	}

	/** The other cell a two-block block fills when placed from {@code pos} (bed head, upper half), or null. */
	public static BlockPos companion(BlockPos pos, BlockState state) {
		if (state.getBlock() instanceof BedBlock && state.getValue(BedBlock.PART) == BedPart.FOOT) {
			return pos.relative(state.getValue(BedBlock.FACING));
		}
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
			return pos.above();
		}
		return null;
	}

	/** For the half that is placed together with another (bed head, upper half): where that other half goes; else null. */
	public static BlockPos primaryOf(BlockPos pos, BlockState state) {
		if (state.getBlock() instanceof BedBlock && state.getValue(BedBlock.PART) == BedPart.HEAD) {
			return pos.relative(state.getValue(BedBlock.FACING).getOpposite());
		}
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
			return pos.below();
		}
		return null;
	}

	public static BlockState primaryState(BlockState state) {
		if (state.getBlock() instanceof BedBlock) {
			return state.setValue(BedBlock.PART, BedPart.FOOT);
		}
		return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
				? state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER) : state;
	}

	/** A standing torch with nothing below goes on a wall next to it (as a player would place it). */
	static BlockState adapt(Level level, BlockPos pos, BlockState state) {
		net.minecraft.world.level.block.Block wall = state.is(net.minecraft.world.level.block.Blocks.TORCH) ? net.minecraft.world.level.block.Blocks.WALL_TORCH
				: state.is(net.minecraft.world.level.block.Blocks.SOUL_TORCH) ? net.minecraft.world.level.block.Blocks.SOUL_WALL_TORCH
				: state.is(net.minecraft.world.level.block.Blocks.REDSTONE_TORCH) ? net.minecraft.world.level.block.Blocks.REDSTONE_WALL_TORCH : null;
		if (wall == null || state.canSurvive(level, pos)) {
			return state;
		}
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockState w = wall.defaultBlockState().setValue(WallTorchBlock.FACING, d);
			if (w.canSurvive(level, pos)) {
				return w;
			}
		}
		return state;
	}

	/** Checks that placement is possible (other than reach and having the item); returns a reason or null. */
	public static String problem(AgentPlayer agent, BlockPos pos, BlockState state) {
		var level = agent.serverLevel();
		BlockState existing = level.getBlockState(pos);
		if (!existing.canBeReplaced()) {
			return Blocks.id(existing) + " is in the way at " + pos.toShortString();
		}
		boolean support = false;
		for (Direction d : Direction.values()) {
			BlockState n = level.getBlockState(pos.relative(d));
			if (!n.isAir() && n.getFluidState().isEmpty()) {
				support = true;
				break;
			}
		}
		if (!support) {
			return "nothing to place against at " + pos.toShortString();
		}
		BlockPos primary = primaryOf(pos, state);
		if (primary != null) {
			return problem(agent, primary, primaryState(state));
		}
		state = adapt(level, pos, state);
		if (!state.canSurvive(level, pos)) {
			return Blocks.id(state) + " cannot stay at " + pos.toShortString()
					+ (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) || state.is(net.minecraft.tags.BlockTags.STANDING_SIGNS)
					|| state.is(net.minecraft.world.level.block.Blocks.TORCH) ? " (it needs a solid block below" + (state.is(net.minecraft.world.level.block.Blocks.TORCH) ? " or beside" : "") + ")" : "");
		}
		BlockPos other = companion(pos, state);
		if (other != null) {
			BlockState o = level.getBlockState(other);
			if (!o.canBeReplaced()) {
				return Blocks.id(state) + " needs a free second block at " + other.toShortString() + " (" + Blocks.id(o) + " is there)";
			}
		}
		return null;
	}

	@Override
	public Status tick() {
		if (Inventories.count(agent.getInventory(), item) == 0) {
			throw new Failure("no " + Inventories.id(item) + " in the inventory");
		}
		if (approach == null) {
			if (agent.serverLevel().getBlockState(pos) == state && (companion(pos, state) == null
					|| agent.serverLevel().getBlockState(companion(pos, state)).is(state.getBlock()))) {
				result.addProperty("alreadyThere", Blocks.toString(state));
				return Status.DONE;
			}
			String problem = problem(agent, pos, state);
			if (problem != null) {
				throw new Failure(problem);
			}
			approach = new GotoTask(agent, clearOf(pos, companion(pos, state)), "a spot within reach of " + pos.toShortString(), true);
		}
		if (approach.tick() == Status.RUNNING) {
			return Status.RUNNING;
		}
		place(agent, pos, state);
		result.addProperty("placed", Blocks.toString(state));
		return Status.DONE;
	}

	/**
	 * Within reach, but not so close that the agent's body overlaps the target: it stops anywhere
	 * at any point inside a cell. Diagonal adjacency is not enough: the player's bounding box
	 * can overlap the corner of the target block. Fractional feet height can reach a third layer.
	 */
	static Pathfinder.Goal clearOf(BlockPos pos) {
		return clearOf(pos, null);
	}

	/** {@link #clearOf(BlockPos)}, also keeping the body out of a second cell (a bed's head). */
	static Pathfinder.Goal clearOf(BlockPos pos, BlockPos also) {
		Pathfinder.Goal reach = Pathfinder.withinReach(pos, MineTask.REACH - 0.3);
		return new Pathfinder.Goal() {
			@Override
			public boolean reached(BlockPos feet) {
				boolean bodyHeight = pos.getY() >= feet.getY() && pos.getY() <= feet.getY() + 2;
				int separation = Math.max(Math.abs(feet.getX() - pos.getX()), Math.abs(feet.getZ() - pos.getZ()));
				return reach.reached(feet) && (!bodyHeight || separation >= 2) && (also == null || clear(feet, also));
			}

			@Override
			public double estimate(BlockPos feet) {
				return reach.estimate(feet);
			}
		};
	}

	private static boolean clear(BlockPos feet, BlockPos cell) {
		boolean bodyHeight = cell.getY() >= feet.getY() && cell.getY() <= feet.getY() + 2;
		return !bodyHeight || Math.max(Math.abs(feet.getX() - cell.getX()), Math.abs(feet.getZ() - cell.getZ())) >= 2;
	}

	/**
	 * Places like a player: holds the item, sneaks (so a chest or door next to it is not opened)
	 * and right-clicks a face of a neighbouring block, letting the item's own code place the
	 * block (consuming the item, finishing beds and doors, choosing a wall torch...). The click
	 * face and the way it looks are picked so the game produces the requested orientation; if a
	 * detail still differs (e.g. a door hinge), the same block is turned to match.
	 * Caller has checked reach, item and {@link #problem}.
	 */
	static void place(AgentPlayer agent, BlockPos pos, BlockState state) {
		var level = agent.serverLevel();
		BlockPos other = companion(pos, state);
		if (!state.getCollisionShape(level, pos).isEmpty() && (agent.getBoundingBox().intersects(new AABB(pos))
				|| other != null && agent.getBoundingBox().intersects(new AABB(other)))) {
			throw new Failure("the agent is standing where " + pos.toShortString() + " should go");
		}
		Item item = state.getBlock().asItem();
		Inventories.holdItem(agent.getInventory(), item);
		Click click = bestClick(agent, pos, state);
		if (click == null) {
			throw new Failure("no face to click to place " + Blocks.id(state) + " at " + pos.toShortString()
					+ " (it needs a solid neighbour to place against)");
		}
		agent.setYRot(click.yaw);
		agent.setYHeadRot(click.yaw);
		agent.setXRot(click.pitch);
		InteractionResult r;
		agent.setShiftKeyDown(true);
		try {
			r = agent.gameMode.useItemOn(agent, level, agent.getMainHandItem(), InteractionHand.MAIN_HAND, click.hit);
		} finally {
			agent.setShiftKeyDown(false);
		}
		BlockState placed = level.getBlockState(pos);
		if (!r.consumesAction() || placed.getBlock().asItem() != item) {
			throw new Failure("placing " + Blocks.id(state) + " at " + pos.toShortString() + " did not work (" + Blocks.id(placed) + " is there)");
		}
		agent.swing(InteractionHand.MAIN_HAND);
		if (placed != state && placed.getBlock() == state.getBlock() && java.util.Objects.equals(companion(pos, placed), other)) {
			// Same block, same cells; only a detail differs: turn it like the blueprint says.
			level.setBlock(pos, state, 3);
			if (other != null && level.getBlockState(other).is(state.getBlock())) {
				level.setBlock(other, secondaryState(state), 3);
			}
		}
	}

	/** The other half of a two-block block placed from its first half. */
	static BlockState secondaryState(BlockState state) {
		if (state.getBlock() instanceof BedBlock) {
			return state.setValue(BedBlock.PART, BedPart.HEAD);
		}
		return state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
	}

	private record Click(BlockHitResult hit, float yaw, float pitch, int score) {
	}

	/**
	 * Tries clicking each usable neighbour face (and the target itself when it is replaceable,
	 * like grass), at the upper and lower half, looking each way, and keeps the click whose
	 * placement comes closest to {@code state}. Nothing is changed while trying.
	 */
	@org.jetbrains.annotations.Nullable
	private static Click bestClick(AgentPlayer agent, BlockPos pos, BlockState state) {
		var level = agent.serverLevel();
		ItemStack stack = agent.getMainHandItem();
		java.util.List<BlockHitResult> hits = new java.util.ArrayList<>();
		for (Direction d : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.UP}) {
			BlockPos n = pos.relative(d);
			BlockState ns = level.getBlockState(n);
			if (ns.isAir() || ns.canBeReplaced() || !ns.getFluidState().isEmpty() && ns.getCollisionShape(level, n).isEmpty()) {
				continue;
			}
			Direction face = d.getOpposite();
			Vec3 c = Vec3.atCenterOf(n).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.5));
			if (face.getAxis().isHorizontal()) {
				hits.add(new BlockHitResult(c.add(0, 0.25, 0), face, n, false));
				hits.add(new BlockHitResult(c.add(0, -0.25, 0), face, n, false));
			} else {
				hits.add(new BlockHitResult(c, face, n, false));
			}
		}
		if (!level.getBlockState(pos).isAir() && level.getBlockState(pos).canBeReplaced()) {
			hits.add(new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
		}
		float yaw0 = agent.getYRot(), pitch0 = agent.getXRot();
		Click best = null;
		try {
			for (BlockHitResult hit : hits) {
				for (float yaw : new float[]{0, 90, 180, 270}) {
					for (float pitch : new float[]{30, 85, -85}) {
						agent.setYRot(yaw);
						agent.setXRot(pitch);
						BlockPlaceContext ctx = new BlockPlaceContext(agent, InteractionHand.MAIN_HAND, stack, hit);
						if (!ctx.getClickedPos().equals(pos) || !ctx.canPlace()) {
							continue;
						}
						for (var block : new net.minecraft.world.level.block.Block[]{
								stack.getItem() instanceof net.minecraft.world.item.BlockItem bi ? bi.getBlock() : state.getBlock(), state.getBlock()}) {
							BlockState result;
							try {
								result = block.getStateForPlacement(ctx);
							} catch (RuntimeException e) {
								continue;
							}
							if (result == null || !result.canSurvive(level, pos) || result.getBlock().asItem() != state.getBlock().asItem()) {
								continue;
							}
							int score = score(result, state);
							if (best == null || score > best.score) {
								best = new Click(hit, yaw, pitch, score);
							}
						}
					}
				}
			}
		} finally {
			agent.setYRot(yaw0);
			agent.setXRot(pitch0);
		}
		return best;
	}

	/** How close a placement result is to the wanted state: same block first, then matching properties. */
	private static int score(BlockState result, BlockState wanted) {
		if (result == wanted) {
			return 10_000;
		}
		int s = result.getBlock() == wanted.getBlock() ? 1000 : 0;
		for (var prop : wanted.getProperties()) {
			if (result.hasProperty(prop) && result.getValue(prop).equals(wanted.getValue(prop))) {
				s += 10;
			}
		}
		return s;
	}
}
