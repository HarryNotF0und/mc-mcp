package dev.haochen.mcmcp.agent;

import dev.haochen.mcmcp.api.Json;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import org.jetbrains.annotations.Nullable;

/**
 * Walks to a bed (the given one or the nearest within 16 blocks), lies down like a player (which
 * also sets the respawn point) and stays until it is woken: at morning once enough players sleep
 * (spectators, e.g. someone watching the agent, do not count), or when the job is cancelled.
 */
public final class SleepTask extends AgentTask {
	private static final int SEARCH = 16;

	private BlockPos bed;
	private GotoTask approach;
	private boolean slept;

	public SleepTask(AgentPlayer agent, @Nullable BlockPos bed) {
		super(agent);
		this.bed = bed;
	}

	@Override
	public Status tick() {
		var level = agent.serverLevel();
		if (slept) {
			if (agent.isSleeping()) {
				return Status.RUNNING;
			}
			result.addProperty("woke", true);
			result.addProperty("timeOfDay", level.getDayTime() % 24000);
			return Status.DONE;
		}
		if (approach == null) {
			if (!BedBlock.canSetSpawn(level)) {
				throw new Failure("beds explode in this dimension");
			}
			bed = bed == null ? nearestBed() : head(bed);
			if (bed == null) {
				throw new Failure("no bed within " + SEARCH + " blocks (pass pos, or craft and place one: bed needs 3 wool + 3 planks)");
			}
			if (level.getBlockState(bed).getValue(BedBlock.OCCUPIED)) {
				throw new Failure("the bed at " + bed.toShortString() + " is occupied");
			}
			result.add("bed", Json.blockPos(bed));
			approach = new GotoTask(agent, Pathfinder.near(bed, 1.5), "the bed at " + bed.toShortString(), false);
		}
		if (approach.tick() == Status.RUNNING) {
			return Status.RUNNING;
		}
		agent.stop();
		var outcome = agent.startSleepInBed(bed);
		outcome.ifLeft(problem -> {
			throw new Failure(switch (problem) {
				case NOT_POSSIBLE_NOW -> "can only sleep at night or during a thunderstorm (time of day "
						+ level.getDayTime() % 24000 + "; night starts at 12542); the respawn point was set";
				case NOT_SAFE -> "monsters are nearby; deal with them first (agent_attack)";
				case OBSTRUCTED -> "the bed is obstructed";
				case TOO_FAR_AWAY -> "could not get close enough to the bed";
				case NOT_POSSIBLE_HERE -> "cannot sleep in this dimension";
				default -> "cannot sleep now";
			});
		});
		slept = true;
		result.addProperty("sleeping", true);
		return Status.RUNNING;
	}

	@Nullable
	private BlockPos nearestBed() {
		BlockPos at = agent.blockPosition();
		BlockPos best = null;
		var level = agent.serverLevel();
		for (BlockPos p : BlockPos.withinManhattan(at, SEARCH, 4, SEARCH)) {
			if (level.isLoaded(p) && level.getBlockState(p).getBlock() instanceof BedBlock) {
				BlockPos h = head(p);
				if (h != null && !level.getBlockState(h).getValue(BedBlock.OCCUPIED)) {
					best = h.immutable();
					break;
				}
			}
		}
		return best;
	}

	@Nullable
	private BlockPos head(BlockPos p) {
		BlockState s = agent.serverLevel().getBlockState(p);
		if (!(s.getBlock() instanceof BedBlock)) {
			throw new Failure("no bed at " + p.toShortString());
		}
		return s.getValue(BedBlock.PART) == BedPart.HEAD ? p.immutable() : p.relative(s.getValue(BedBlock.FACING)).immutable();
	}

	@Override
	public void abort() {
		if (agent.isSleeping()) {
			agent.stopSleepInBed(true, true);
		}
		super.abort();
	}
}
