package dev.haochen.mcmcp.agent;

import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;

/**
 * What the agent does on its own between tool calls, every tick, like a player's reflexes:
 * hit back at mobs that attack it and eat when hungry. While a reflex is acting, the agent's job
 * pauses (see {@link AgentJob}) and continues afterwards.
 */
public final class Reflexes {
	/** Per-agent settings, kept by name across respawns. */
	public static final class Settings {
		public boolean autoDefend = true;
		public boolean autoEat = true;
		/** Eat when the food level is at or below this (0-19). */
		public int eatBelow = 14;
		/** A running job stops when health is at or below this while hostile mobs are close (0 = never). */
		public int stopJobsBelowHealth = 6;

		public JsonObject toJson() {
			JsonObject o = new JsonObject();
			o.addProperty("autoDefend", autoDefend);
			o.addProperty("autoEat", autoEat);
			o.addProperty("eatBelow", eatBelow);
			o.addProperty("stopJobsBelowHealth", stopJobsBelowHealth);
			return o;
		}
	}

	/** How far a mob can be for the agent to go after it. */
	private static final double DEFEND_RANGE = 8;
	/** Give up on a mob after this long out of sight, or this long without hurting it. */
	private static final int LOST_SIGHT_TICKS = 40;
	private static final int NO_PROGRESS_TICKS = 160;
	/** A mob given up on is ignored this long (unless it hurts the agent again). */
	private static final int IGNORE_TICKS = 600;

	private final Settings settings;
	@Nullable
	private LivingEntity fighting;
	private boolean eating;
	private int kills;
	private int outOfSight;
	private int sinceProgress;
	private float targetHealth;
	private final java.util.Map<Integer, Long> ignored = new java.util.HashMap<>();
	private String lastGaveUp;

	public Reflexes(Settings settings) {
		this.settings = settings;
	}

	public Settings settings() {
		return settings;
	}

	/** True while a reflex is controlling the agent. */
	public boolean active() {
		return fighting != null || eating;
	}

	public JsonObject toJson() {
		JsonObject o = settings.toJson();
		if (fighting != null) {
			o.addProperty("doing", "fighting " + BuiltInRegistries.ENTITY_TYPE.getKey(fighting.getType()));
		} else if (eating) {
			o.addProperty("doing", "eating");
		}
		if (kills > 0) {
			o.addProperty("kills", kills);
		}
		if (lastGaveUp != null) {
			o.addProperty("lastGaveUp", lastGaveUp);
		}
		return o;
	}

	/** Called every tick before the agent's own tick. */
	void tick(AgentPlayer agent) {
		GameType mode = agent.gameMode.getGameModeForPlayer();
		if (agent.isDeadOrDying() || agent.isSleeping() || (mode != GameType.SURVIVAL && mode != GameType.ADVENTURE)) {
			fighting = null;
			eating = false;
			return;
		}
		if (eating && !agent.isUsingItem()) {
			eating = false;
		}
		defend(agent);
		if (fighting == null && !eating && settings.autoEat && !agent.isUsingItem() && hungry(agent)) {
			int food = Food.choose(agent, null, agent.getFoodData().getFoodLevel() <= 6);
			if (food >= 0) {
				agent.zza = 0;
				agent.xxa = 0;
				String what = Inventories.id(agent.getInventory().items.get(food).getItem());
				eating = Food.start(agent, food);
				if (eating) {
					agent.event("eating " + what + " (reflex, food was " + agent.getFoodData().getFoodLevel() + ")");
				}
			}
		}
	}

	private boolean hungry(AgentPlayer agent) {
		int food = agent.getFoodData().getFoodLevel();
		return food <= settings.eatBelow || (food < 20 && agent.getHealth() <= agent.getMaxHealth() / 2);
	}

	private void defend(AgentPlayer agent) {
		if (!settings.autoDefend) {
			stopFighting(agent);
			return;
		}
		long now = agent.serverLevel().getGameTime();
		if (fighting != null) {
			String giveUp = null;
			if (fighting.isDeadOrDying()) {
				kills++;
				agent.event("killed " + BuiltInRegistries.ENTITY_TYPE.getKey(fighting.getType()) + " (reflex)");
			} else if (!fighting.isAlive() || fighting.level() != agent.level() || fighting.distanceTo(agent) > DEFEND_RANGE + 4) {
				giveUp = "out of range";
			} else {
				outOfSight = agent.hasLineOfSight(fighting) ? 0 : outOfSight + 1;
				if (fighting.getHealth() < targetHealth || Combat.inReach(agent, fighting)) {
					sinceProgress = 0;
				} else {
					sinceProgress++;
				}
				targetHealth = Math.min(targetHealth, fighting.getHealth());
				if (outOfSight > LOST_SIGHT_TICKS) {
					giveUp = "lost sight";
				} else if (sinceProgress > NO_PROGRESS_TICKS) {
					giveUp = "cannot get at it";
				}
			}
			if (giveUp != null) {
				lastGaveUp = BuiltInRegistries.ENTITY_TYPE.getKey(fighting.getType()) + ": " + giveUp;
				agent.event("stopped fighting " + lastGaveUp);
				ignored.put(fighting.getId(), now + IGNORE_TICKS);
			}
			if (fighting.isDeadOrDying() || giveUp != null) {
				stopFighting(agent);
			}
		}
		if (fighting == null) {
			ignored.values().removeIf(until -> until < now);
			fighting = agent.serverLevel().getEntitiesOfClass(LivingEntity.class, agent.getBoundingBox().inflate(DEFEND_RANGE),
							e -> Combat.threatens(agent, e) && agent.hasLineOfSight(e) && !ignoredNow(agent, e))
					.stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(agent))).orElse(null);
			if (fighting == null) {
				return;
			}
			outOfSight = 0;
			sinceProgress = 0;
			targetHealth = fighting.getHealth();
			agent.event("fighting " + BuiltInRegistries.ENTITY_TYPE.getKey(fighting.getType()) + " (reflex)");
			if (agent.isUsingItem()) {
				agent.releaseUsingItem();
				eating = false;
			}
			Combat.holdBestWeapon(agent);
		}
		fight(agent, fighting);
	}

	/** Ignored, unless it hit the agent in the last second (then it is clearly reachable). */
	private boolean ignoredNow(AgentPlayer agent, LivingEntity e) {
		Long until = ignored.get(e.getId());
		if (until == null) {
			return false;
		}
		boolean justHit = agent.getLastHurtByMob() == e && agent.tickCount - agent.getLastHurtByMobTimestamp() < 20;
		if (justHit) {
			ignored.remove(e.getId());
		}
		return !justHit;
	}

	private void stopFighting(AgentPlayer agent) {
		if (fighting != null) {
			agent.zza = 0;
			agent.setJumping(false);
		}
		fighting = null;
	}

	/** Hostile or attacking mobs within 6 blocks that can see the agent. */
	public static int threatCount(AgentPlayer agent) {
		return agent.serverLevel().getEntitiesOfClass(LivingEntity.class, agent.getBoundingBox().inflate(6),
				e -> e.isAlive() && (Combat.threatens(agent, e) || Combat.hostile(e) && e instanceof net.minecraft.world.entity.Mob m
						&& m.getTarget() == agent) && e.hasLineOfSight(agent)).size();
	}

	/** One tick of melee against {@code e}: back off from a fusing creeper, close in, hit on cooldown. */
	static void fight(AgentPlayer agent, Entity e) {
		if (e instanceof Creeper c && c.getSwellDir() > 0 && c.distanceTo(agent) < 4) {
			Combat.lookAt(agent, e);
			Combat.approach(agent, e, true);
			return;
		}
		if (Combat.inReach(agent, e)) {
			agent.zza = 0;
			agent.setJumping(false);
		} else {
			Combat.approach(agent, e, false);
		}
		Combat.strike(agent, e);
	}
}
