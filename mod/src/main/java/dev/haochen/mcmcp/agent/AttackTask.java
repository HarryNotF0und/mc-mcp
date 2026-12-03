package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/**
 * Hunts and kills mobs with melee: picks the nearest matching mob in sight, paths to it (re-planning
 * as it moves), hits it on the attack cooldown with the best weapon, repeats until {@code count}
 * kills, then optionally picks up the drops. Never attacks players.
 */
public final class AttackTask extends AgentTask {
	private static final int GIVE_UP_TICKS = 600;

	@Nullable
	private final EntityType<?> type;
	private final int entityId;
	private final int count;
	private final double radius;
	private final boolean collect;
	private final Set<Integer> unreachable = new HashSet<>();
	private final JsonArray killed = new JsonArray();
	private LivingEntity target;
	private GotoTask approach;
	private BlockPos approachGoal;
	private int ticksOnTarget;
	private CollectTask collecting;

	/** {@code type} null = any hostile mob; {@code entityId} >= 0 = exactly that entity. */
	public AttackTask(AgentPlayer agent, @Nullable EntityType<?> type, int entityId, int count, double radius, boolean collect) {
		super(agent);
		this.type = type;
		this.entityId = entityId;
		this.count = count;
		this.radius = radius;
		this.collect = collect;
		result.add("killed", killed);
	}

	@Override
	public Status tick() {
		if (collecting != null) {
			if (collecting.tick() == Status.DONE) {
				result.add("collected", collecting.result().get("collected"));
				return Status.DONE;
			}
			return Status.RUNNING;
		}
		if (target != null && !target.isAlive()) {
			JsonObject k = new JsonObject();
			k.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString());
			k.add("at", dev.haochen.mcmcp.api.Json.blockPos(target.blockPosition()));
			killed.add(k);
			target = null;
			approach = null;
			if (killed.size() >= count || entityId >= 0) {
				return finish();
			}
		}
		if (target != null && (++ticksOnTarget > GIVE_UP_TICKS || target.distanceTo(agent) > radius + 8)) {
			unreachable.add(target.getId());
			target = null;
			approach = null;
		}
		if (target == null) {
			target = pick();
			if (target == null) {
				if (killed.isEmpty()) {
					throw new Failure(entityId >= 0 ? "entity " + entityId + " is gone, out of sight or out of reach"
							: "no " + (type == null ? "hostile mob" : BuiltInRegistries.ENTITY_TYPE.getKey(type).toString())
							+ " in sight within " + (int) radius + " blocks" + (unreachable.isEmpty() ? "" : " that it can reach"));
				}
				result.addProperty("note", "only " + killed.size() + " of " + count + " found");
				return finish();
			}
			ticksOnTarget = 0;
			Combat.holdBestWeapon(agent);
		}
		if (Combat.inReach(agent, target) || (agent.distanceTo(target) < 4 && agent.hasLineOfSight(target))) {
			approach = null;
			Reflexes.fight(agent, target);
			return Status.RUNNING;
		}
		BlockPos goal = target.blockPosition();
		if (approach == null || approachGoal.distManhattan(goal) > 2) {
			approach = new GotoTask(agent, Pathfinder.near(goal, 1.5), "the " + BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getPath(), false);
			approachGoal = goal;
		}
		try {
			if (approach.tick() == Status.DONE) {
				approach = null;
			}
		} catch (Failure f) {
			unreachable.add(target.getId());
			target = null;
			approach = null;
		}
		return Status.RUNNING;
	}

	private Status finish() {
		agent.stop();
		if (collect && !killed.isEmpty()) {
			collecting = new CollectTask(agent, 8);
			return Status.RUNNING;
		}
		return Status.DONE;
	}

	@Nullable
	private LivingEntity pick() {
		return agent.serverLevel().getEntitiesOfClass(LivingEntity.class, agent.getBoundingBox().inflate(radius), e -> {
			if (!e.isAlive() || e == agent || e instanceof Player || e instanceof ArmorStand || unreachable.contains(e.getId())) {
				return false;
			}
			if (entityId >= 0) {
				return e.getId() == entityId;
			}
			return (type == null ? Combat.hostile(e) : e.getType() == type) && agent.hasLineOfSight(e);
		}).stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(agent))).orElse(null);
	}

	@Override
	public void abort() {
		if (approach != null) {
			approach.abort();
		}
		super.abort();
	}
}
