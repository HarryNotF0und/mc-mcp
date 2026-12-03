package dev.haochen.mcmcp.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Melee like a player: best weapon, attack cooldown, reach and line of sight. */
public final class Combat {
	/** Vanilla survival entity interaction range. */
	public static final double REACH = 3.0;

	private Combat() {
	}

	public static boolean hostile(Entity e) {
		return e instanceof Enemy && e instanceof LivingEntity;
	}

	/** A living mob that is (or recently was) attacking the agent. */
	public static boolean threatens(AgentPlayer agent, Entity e) {
		if (!(e instanceof LivingEntity l) || !l.isAlive() || e instanceof Player) {
			return false;
		}
		if (e instanceof Mob mob && mob.getTarget() == agent) {
			return true;
		}
		return agent.getLastHurtByMob() == e && agent.tickCount - agent.getLastHurtByMobTimestamp() < 200;
	}

	/** Extra melee damage of a stack held in the main hand (0 for a bare hand or non-weapons). */
	public static double damage(ItemStack stack) {
		ItemAttributeModifiers mods = stack.getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
		double[] sum = {0};
		mods.forEach(EquipmentSlot.MAINHAND, (attr, mod) -> {
			if (attr.is(Attributes.ATTACK_DAMAGE) && mod.operation() == AttributeModifier.Operation.ADD_VALUE) {
				sum[0] += mod.amount();
			}
		});
		return sum[0];
	}

	/** Holds the item that hits hardest; keeps the current one on ties. */
	public static void holdBestWeapon(AgentPlayer agent) {
		Inventory inv = agent.getInventory();
		double best = damage(inv.getSelected());
		int slot = -1;
		for (int i = 0; i < inv.items.size(); i++) {
			double d = damage(inv.items.get(i));
			if (d > best) {
				best = d;
				slot = i;
			}
		}
		if (slot >= 0) {
			Inventories.toHand(inv, slot);
		}
	}

	public static boolean inReach(AgentPlayer agent, Entity e) {
		return agent.canInteractWithEntity(e, 0) && agent.hasLineOfSight(e);
	}

	public static void lookAt(AgentPlayer agent, Entity e) {
		Vec3 eye = agent.getEyePosition();
		Vec3 to = e.getBoundingBox().getCenter();
		double dx = to.x - eye.x, dy = to.y - eye.y, dz = to.z - eye.z;
		float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
		float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
		agent.setYRot(yaw);
		agent.setYHeadRot(yaw);
		agent.setXRot(pitch);
	}

	/** Faces the target and hits it once the attack cooldown has recovered; true if it hit. */
	public static boolean strike(AgentPlayer agent, Entity e) {
		lookAt(agent, e);
		if (!inReach(agent, e) || agent.getAttackStrengthScale(0.5f) < 0.95f) {
			return false;
		}
		agent.attack(e);
		agent.swing(InteractionHand.MAIN_HAND);
		return true;
	}

	/**
	 * Walks straight at (or, with {@code away}, from) a nearby entity without pathfinding; used for
	 * short melee distances. Refuses to step towards a drop or a dangerous block.
	 */
	public static void approach(AgentPlayer agent, Entity e, boolean away) {
		Vec3 d = e.position().subtract(agent.position());
		if (away) {
			d = d.reverse();
		}
		float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
		agent.setYRot(yaw);
		agent.setYHeadRot(yaw);
		Vec3 dir = new Vec3(d.x, 0, d.z).normalize();
		BlockPos next = BlockPos.containing(agent.position().add(dir.scale(0.8)));
		if (!safeStep(agent, next)) {
			agent.zza = 0;
			agent.setJumping(false);
			return;
		}
		agent.zza = 1;
		agent.xxa = 0;
		agent.setJumping(agent.horizontalCollision || agent.isInWater());
	}

	/** Moves away from {@code e}, turning up to 90 degrees either way when straight away is blocked or unsafe. */
	public static void flee(AgentPlayer agent, Entity e) {
		Vec3 away = agent.position().subtract(e.position());
		double base = Math.atan2(away.z, away.x);
		for (double turn : new double[]{0, 0.5, -0.5, 1.0, -1.0, 1.57, -1.57}) {
			Vec3 dir = new Vec3(Math.cos(base + turn), 0, Math.sin(base + turn));
			BlockPos next = BlockPos.containing(agent.position().add(dir.scale(0.8)));
			var level = agent.serverLevel();
			boolean open = level.getBlockState(next.above()).getCollisionShape(level, next.above()).isEmpty();
			if (open && safeStep(agent, next)) {
				float yaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
				agent.setYRot(yaw);
				agent.setYHeadRot(yaw);
				agent.zza = 1;
				agent.xxa = 0;
				agent.setSprinting(agent.getFoodData().getFoodLevel() > 6);
				agent.setJumping(agent.horizontalCollision || agent.isInWater());
				return;
			}
		}
		agent.zza = 0;
		agent.setJumping(false);
	}

	private static boolean safeStep(AgentPlayer agent, BlockPos feet) {
		var level = agent.serverLevel();
		for (int dy = 0; dy >= -3; dy--) {
			BlockState s = level.getBlockState(feet.offset(0, dy - 1, 0));
			if (Pathfinder.hazard(s)) {
				return false;
			}
			if (!s.getCollisionShape(level, feet.offset(0, dy - 1, 0)).isEmpty() || !s.getFluidState().isEmpty()) {
				return !Pathfinder.hazard(level.getBlockState(feet.offset(0, dy, 0)));
			}
		}
		return false;
	}
}
