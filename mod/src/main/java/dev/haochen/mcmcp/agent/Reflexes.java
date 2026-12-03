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

		public JsonObject toJson() {
			JsonObject o = new JsonObject();
			o.addProperty("autoDefend", autoDefend);
			o.addProperty("autoEat", autoEat);
			o.addProperty("eatBelow", eatBelow);
			return o;
		}
	}

	/** How far a mob can be for the agent to go after it. */
	private static final double DEFEND_RANGE = 8;

	private final Settings settings;
	@Nullable
	private LivingEntity fighting;
	private boolean eating;
	private int kills;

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
				eating = Food.start(agent, food);
			}
		}
	}

	private boolean hungry(AgentPlayer agent) {
		int food = agent.getFoodData().getFoodLevel();
		return food <= settings.eatBelow || (food < 20 && agent.getHealth() <= agent.getMaxHealth() / 2);
	}

	private void defend(AgentPlayer agent) {
		if (!settings.autoDefend) {
			fighting = null;
			return;
		}
		if (fighting != null && (!fighting.isAlive() || fighting.distanceTo(agent) > DEFEND_RANGE + 4)) {
			if (!fighting.isAlive()) {
				kills++;
			}
			fighting = null;
			agent.zza = 0;
			agent.setJumping(false);
		}
		if (fighting == null) {
			fighting = agent.serverLevel().getEntitiesOfClass(LivingEntity.class, agent.getBoundingBox().inflate(DEFEND_RANGE),
							e -> Combat.threatens(agent, e) && agent.hasLineOfSight(e))
					.stream().min(Comparator.comparingDouble(e -> e.distanceToSqr(agent))).orElse(null);
			if (fighting == null) {
				return;
			}
			if (agent.isUsingItem()) {
				agent.releaseUsingItem();
				eating = false;
			}
			Combat.holdBestWeapon(agent);
		}
		fight(agent, fighting);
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
