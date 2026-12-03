package dev.haochen.mcmcp.agent;

import net.minecraft.core.BlockPos;

import java.util.List;

import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;

/**
 * Walks to a goal: plans with {@link Pathfinder}, breaks the blocks a step needs (when digging is
 * allowed), steers along the path, and re-plans when the path ends short of the goal or the agent
 * stops making progress (blocked by a mob, slipped off a ledge, ...). Fails after a few re-plans.
 */
public final class GotoTask extends AgentTask {
	private static final int STUCK_TICKS = 50;
	private static final int MAX_REPLANS = 4;

	private final Pathfinder.Goal goal;
	private final String what;
	private final boolean dig;
	private List<Pathfinder.Step> steps;
	private Miner miner;
	private int replans;
	private int dug;
	private double bestRemaining = Double.MAX_VALUE;
	private int ticksSinceProgress;
	/** Remaining distance when the current plan was made (re-plans that follow progress are free). */
	private double remainingAtPlan = Double.MAX_VALUE;
	private final java.util.List<BlockPos> opened = new java.util.ArrayList<>();

	public GotoTask(AgentPlayer agent, Pathfinder.Goal goal, String what, boolean dig) {
		super(agent);
		this.goal = goal;
		this.what = what;
		this.dig = dig;
	}

	@Override
	public Status tick() {
		BlockPos feet = agent.blockPosition();
		closeDoorsBehind(false);
		if (goal.reached(feet) && (agent.onGround() || agent.isInWater())) {
			agent.stop();
			closeDoorsBehind(true);
			result.addProperty("reached", true);
			if (dug > 0) {
				result.addProperty("blocksDug", dug);
			}
			return Status.DONE;
		}
		if (steps == null) {
			plan(feet);
		}
		// Break whatever the next step needs before walking into it; open doors and gates on the way.
		int i = agent.waypointIndex();
		if (i < steps.size()) {
			openDoors(steps.get(i).feet());
			for (BlockPos b : steps.get(i).dig()) {
				if (!agent.serverLevel().getBlockState(b).isAir()) {
					if (miner == null || !miner.pos().equals(b)) {
						miner = new Miner(b);
					}
					if (miner.tick(agent)) {
						miner = null;
						dug++;
					}
					ticksSinceProgress = 0;
					return Status.RUNNING;
				}
			}
		}
		double remaining = goal.estimate(feet);
		if (remaining < bestRemaining - 0.25) {
			bestRemaining = remaining;
			ticksSinceProgress = 0;
		} else if (++ticksSinceProgress > STUCK_TICKS) {
			replan(feet, "stuck");
		}
		if (!agent.steer() && (agent.onGround() || agent.isInWater())) {
			// Path used up but goal not reached (e.g. we were pushed): plan again from here.
			replan(feet, "path ended");
		}
		return Status.RUNNING;
	}

	private void replan(BlockPos feet, String why) {
		// Walking a partial path to its end is progress, not a failure.
		boolean progressed = goal.estimate(feet) < remainingAtPlan - 1;
		if (!progressed && ++replans > MAX_REPLANS) {
			throw new Failure("could not reach " + what + ": " + why + " at " + feet.toShortString()
					+ " after " + MAX_REPLANS + " re-plans");
		}
		ticksSinceProgress = 0;
		bestRemaining = Double.MAX_VALUE;
		plan(feet);
	}

	private void plan(BlockPos feet) {
		Pathfinder pf = new Pathfinder(agent, dig);
		steps = pf.find(feet, goal);
		remainingAtPlan = goal.estimate(feet);
		if (steps == null) {
			BlockPos c = pf.closest();
			throw new Failure("no path to " + what + " from " + feet.toShortString()
					+ (c.equals(feet) ? " (no move gets any closer" : " (closest reachable: " + c.toShortString())
					+ "; the agent walks, jumps 1 block, opens doors, drops up to " + pf.maxDrop() + " at its current health"
					+ (dig ? ", and digs through blocks that are safe to dig (not next to fluids or under sand/gravel)"
					: "; pass dig=true to let it dig") + ")");
		}
		if (pf.partial()) {
			result.addProperty("partialPathTo", pf.closest().toShortString());
		}
		agent.setPath(steps.stream().map(Pathfinder.Step::feet).toList());
	}

	/** Opens closed doors and gates in the feet and head cells of the next waypoint. */
	private void openDoors(BlockPos next) {
		var level = agent.serverLevel();
		for (BlockPos p : new BlockPos[]{next, next.above()}) {
			BlockState s = level.getBlockState(p);
			if (!Pathfinder.openable(s) || s.getValue(BlockStateProperties.OPEN)) {
				continue;
			}
			agent.lookAt(p);
			agent.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
			if (s.getBlock() instanceof DoorBlock door) {
				door.setOpen(agent, level, s, p, true);
			} else {
				level.setBlock(p, s.setValue(BlockStateProperties.OPEN, true), 10);
				level.playSound(null, p, net.minecraft.sounds.SoundEvents.FENCE_GATE_OPEN, net.minecraft.sounds.SoundSource.BLOCKS, 1, 1);
				level.gameEvent(agent, net.minecraft.world.level.gameevent.GameEvent.BLOCK_OPEN, p);
			}
			BlockPos base = s.getBlock() instanceof DoorBlock && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER ? p.below() : p;
			if (!opened.contains(base)) {
				opened.add(base.immutable());
			}
			result.addProperty("doorsOpened", opened.size());
		}
	}

	/** Closes doors the agent opened once it is clear of them (or all it can, when {@code all}). */
	private void closeDoorsBehind(boolean all) {
		var level = agent.serverLevel();
		opened.removeIf(p -> {
			if (agent.getBoundingBox().inflate(0.2).intersects(new AABB(p).expandTowards(0, 1, 0))) {
				return false;
			}
			if (!all && agent.blockPosition().distManhattan(p) < 2) {
				return false;
			}
			BlockState s = level.getBlockState(p);
			if (Pathfinder.openable(s) && s.getValue(BlockStateProperties.OPEN)) {
				if (s.getBlock() instanceof DoorBlock door) {
					door.setOpen(agent, level, s, p, false);
				} else {
					level.setBlock(p, s.setValue(BlockStateProperties.OPEN, false), 10);
					level.playSound(null, p, net.minecraft.sounds.SoundEvents.FENCE_GATE_CLOSE, net.minecraft.sounds.SoundSource.BLOCKS, 1, 1);
				}
			}
			return true;
		});
	}

	@Override
	public void abort() {
		if (miner != null) {
			miner.cancel(agent);
		}
		super.abort();
	}
}
