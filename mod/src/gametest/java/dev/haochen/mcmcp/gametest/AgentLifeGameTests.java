package dev.haochen.mcmcp.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.McMcpMod;
import dev.haochen.mcmcp.agent.AgentPlayer;
import dev.haochen.mcmcp.agent.Inventories;
import dev.haochen.mcmcp.api.AgentApiAccess;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.jobs.Job;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.monster.Husk;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;

/**
 * Living in survival: eating (on request and by reflex), hunting, fighting back, chests,
 * furnaces, sleeping, fair perception and watching through the agent's eyes.
 */
public class AgentLifeGameTests implements FabricGameTest {
	private static final String EMPTY = FabricGameTest.EMPTY_STRUCTURE;

	@GameTest(template = EMPTY, batch = "agent_life_eat", timeoutTicks = 600)
	public void eatsOnRequestAndByReflex(GameTestHelper helper) {
		AgentPlayer a = spawn(helper, "EatAgent", new BlockPos(1, 0, 1));
		reflexes("EatAgent", false, false);
		a.getFoodData().setFoodLevel(8);
		a.getInventory().add(new ItemStack(Items.BREAD, 4));
		a.getInventory().add(new ItemStack(Items.ROTTEN_FLESH, 4));
		int[] job = {start("agent.eat", params("EatAgent"))};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertTrue(a.getFoodData().getFoodLevel() >= 18, "ate until nearly full: " + r);
					helper.assertTrue(Inventories.count(a.getInventory(), Items.ROTTEN_FLESH) == 4, "skips food with side effects");
					helper.assertTrue(r.get("eaten").getAsInt() >= 2, "ate bread: " + r);
					// Reflex: hungry with no job running -> eats by itself.
					a.getFoodData().setFoodLevel(10);
					a.getInventory().add(new ItemStack(Items.BREAD, 2));
					reflexes("EatAgent", false, true);
				})
				.thenWaitUntil(() -> helper.assertTrue(a.getFoodData().getFoodLevel() > 10 && !a.isUsingItem(),
						"reflex ate: food " + a.getFoodData().getFoodLevel()))
				.thenExecute(() -> despawn("EatAgent"))
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_hunt", timeoutTicks = 1200)
	public void huntsAPigAndCollectsTheDrops(GameTestHelper helper) {
		// A pen so the pig stays close.
		for (int i = 0; i <= 8; i++) {
			for (BlockPos p : new BlockPos[]{new BlockPos(i, 0, 0), new BlockPos(i, 0, 8), new BlockPos(0, 0, i), new BlockPos(8, 0, i)}) {
				helper.setBlock(p, Blocks.OAK_FENCE);
			}
		}
		AgentPlayer a = spawn(helper, "HuntAgent", new BlockPos(2, 0, 2));
		a.getInventory().add(new ItemStack(Items.IRON_SWORD));
		Pig pig = helper.spawn(EntityType.PIG, new BlockPos(6, 0, 6));
		JsonObject p = params("HuntAgent");
		p.addProperty("target", "minecraft:pig");
		int[] job = {start("agent.attack", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertTrue(!pig.isAlive(), "pig killed");
					helper.assertTrue(r.getAsJsonArray("killed").size() == 1, "one kill reported: " + r);
					helper.assertTrue(Inventories.count(a.getInventory(), Items.PORKCHOP) >= 1, "picked up porkchops: " + r);
					helper.assertTrue(a.getMainHandItem().is(Items.IRON_SWORD), "fought with the sword");
					despawn("HuntAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_defend", timeoutTicks = 1200)
	public void fightsBackWhenAttacked(GameTestHelper helper) {
		var server = helper.getLevel().getServer();
		Difficulty before = server.getWorldData().getDifficulty();
		server.setDifficulty(Difficulty.NORMAL, true);
		AgentPlayer a = spawn(helper, "DefendAgent", new BlockPos(1, 0, 1));
		reflexes("DefendAgent", true, false);
		a.getInventory().add(new ItemStack(Items.IRON_SWORD));
		Husk husk = helper.spawn(EntityType.HUSK, new BlockPos(5, 0, 5));
		husk.setTarget(a);
		// A walk in progress pauses for the fight and finishes afterwards.
		JsonObject go = params("DefendAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(7, 0, 1))));
		int[] job = {start("agent.goto", go)};
		boolean[] paused = {false};
		helper.startSequence()
				.thenWaitUntil(() -> {
					paused[0] |= a.reflexes().active();
					helper.assertTrue(!husk.isAlive(), "husk still alive, health " + husk.getHealth());
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenIdle(2)
				.thenExecute(() -> {
					helper.assertTrue(paused[0], "the reflex took over during the walk");
					server.setDifficulty(before, true);
					helper.assertTrue(a.isAlive(), "agent survived");
					JsonObject state = AgentApiAccess.call("agent.getState", params("DefendAgent"));
					helper.assertTrue(state.getAsJsonObject("reflexes").get("kills").getAsInt() >= 1, "reflex kill counted: " + state);
					despawn("DefendAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_chest", timeoutTicks = 800)
	public void depositsAndWithdrawsFromAChest(GameTestHelper helper) {
		helper.setBlock(new BlockPos(4, 0, 4), Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH));
		AgentPlayer a = spawn(helper, "ChestAgent", new BlockPos(1, 0, 1));
		a.getInventory().add(new ItemStack(Items.COBBLESTONE, 10));
		a.getInventory().add(new ItemStack(Items.STONE_PICKAXE));
		BlockPos chest = helper.absolutePos(new BlockPos(4, 0, 4));
		JsonObject dep = params("ChestAgent");
		dep.add("pos", Json.blockPos(chest));
		dep.addProperty("action", "deposit");
		dep.addProperty("all", true);
		int[] job = {start("agent.container", dep)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					Container c = (Container) helper.getLevel().getBlockEntity(chest);
					helper.assertTrue(c.countItem(Items.COBBLESTONE) == 10, "cobblestone deposited");
					helper.assertTrue(Inventories.count(a.getInventory(), Items.STONE_PICKAXE) == 1, "tools are kept");
					JsonObject w = params("ChestAgent");
					w.add("pos", Json.blockPos(chest));
					w.addProperty("action", "withdraw");
					JsonArray items = new JsonArray();
					JsonObject it = new JsonObject();
					it.addProperty("item", "minecraft:cobblestone");
					it.addProperty("count", 4);
					items.add(it);
					w.add("items", items);
					job[0] = start("agent.container", w);
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					Container c = (Container) helper.getLevel().getBlockEntity(chest);
					helper.assertTrue(Inventories.count(a.getInventory(), Items.COBBLESTONE) == 4 && c.countItem(Items.COBBLESTONE) == 6,
							"withdrew 4: " + result(job[0]));
					despawn("ChestAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_smelt", timeoutTicks = 1600)
	public void smeltsInAFurnace(GameTestHelper helper) {
		helper.setBlock(new BlockPos(4, 0, 4), Blocks.FURNACE);
		AgentPlayer a = spawn(helper, "SmeltAgent", new BlockPos(1, 0, 1));
		a.getInventory().add(new ItemStack(Items.RAW_IRON, 2));
		a.getInventory().add(new ItemStack(Items.COAL, 3));
		a.getInventory().add(new ItemStack(Items.OAK_PLANKS, 8));
		JsonObject p = params("SmeltAgent");
		p.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(4, 0, 4))));
		p.addProperty("item", "minecraft:raw_iron");
		p.addProperty("count", 2);
		int[] job = {start("agent.smelt", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertTrue(Inventories.count(a.getInventory(), Items.IRON_INGOT) == 2, "two ingots: " + r);
					helper.assertTrue(r.get("fuel").getAsString().equals("minecraft:coal") && r.get("fuelAdded").getAsInt() == 1,
							"one coal, preferred over planks: " + r);
					helper.assertTrue(Inventories.count(a.getInventory(), Items.OAK_PLANKS) == 8, "planks untouched");
					despawn("SmeltAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_sleep", timeoutTicks = 1200)
	public void sleepsThroughTheNight(GameTestHelper helper) {
		BlockState foot = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.SOUTH).setValue(BedBlock.PART, BedPart.FOOT);
		helper.setBlock(new BlockPos(4, 0, 4), foot);
		helper.setBlock(new BlockPos(4, 0, 5), foot.setValue(BedBlock.PART, BedPart.HEAD));
		AgentPlayer a = spawn(helper, "SleepAgent", new BlockPos(1, 0, 1));
		var level = helper.getLevel();
		long dayBefore = level.getDayTime();
		// Daytime first: refused with a reason.
		level.setDayTime(dayBefore - dayBefore % 24000 + 1000);
		int[] job = {start("agent.sleep", params("SleepAgent"))};
		helper.startSequence()
				.thenWaitUntil(() -> {
					Job j = McMcpMod.services().jobs().get(job[0]);
					if (!j.state().finished()) {
						throw new GameTestAssertException("still running");
					}
					helper.assertTrue(j.state() == Job.State.FAILED && j.toJson().get("error").getAsString().contains("night"),
							"refuses in the day: " + j.toJson());
					level.setDayTime(level.getDayTime() - level.getDayTime() % 24000 + 13000);
				})
				.thenIdle(3) // the sky darkens on the next level tick
				.thenExecute(() -> job[0] = start("agent.sleep", params("SleepAgent")))
				.thenWaitUntil(() -> helper.assertTrue(a.isSleeping() || McMcpMod.services().jobs().get(job[0]).state().finished(), "lies down"))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(result(job[0]).get("woke").getAsBoolean() && !a.isSleeping(), "woke up: " + result(job[0]));
					helper.assertTrue(a.getRespawnPosition() != null, "respawn point set");
					despawn("SleepAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_look", timeoutTicks = 200)
	public void looksOnlyAtWhatItCanSee(GameTestHelper helper) {
		helper.setBlock(new BlockPos(5, 1, 2), Blocks.DIAMOND_ORE); // floating in the open
		// Buried: diamond ore fully enclosed in stone.
		for (int x = 4; x <= 6; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 5; z <= 7; z++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
				}
			}
		}
		helper.setBlock(new BlockPos(5, 1, 6), Blocks.DIAMOND_ORE);
		AgentPlayer a = spawn(helper, "LookAgent", new BlockPos(1, 0, 1));
		Pig pig = helper.spawn(EntityType.PIG, new BlockPos(2, 0, 4));
		pig.setNoAi(true);
		helper.startSequence()
				.thenIdle(5)
				.thenExecute(() -> {
					JsonObject p = params("LookAgent");
					JsonArray blocks = new JsonArray();
					blocks.add("minecraft:diamond_ore");
					p.add("blocks", blocks);
					JsonObject seen = AgentApiAccess.call("agent.look", p);
					JsonArray b = seen.getAsJsonArray("blocks");
					helper.assertTrue(b.size() == 1 && b.get(0).getAsJsonObject().get("visible").getAsInt() == 1
							&& b.get(0).getAsJsonObject().getAsJsonArray("nearest").get(0).toString()
							.equals(Json.blockPos(helper.absolutePos(new BlockPos(5, 1, 2))).toString()),
							"only the exposed ore: " + b);
					boolean sawPig = false;
					for (var e : seen.getAsJsonArray("entities")) {
						sawPig |= e.getAsJsonObject().get("type").getAsString().equals("minecraft:pig");
					}
					helper.assertTrue(sawPig, "sees the pig: " + seen.getAsJsonArray("entities"));
					helper.assertTrue(seen.has("around") && seen.getAsJsonObject("world").has("timeOfDay"), "senses: " + seen);
					despawn("LookAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_life_watch", timeoutTicks = 200)
	public void watchingSeesThroughTheAgentAndRestores(GameTestHelper helper) {
		AgentPlayer a = spawn(helper, "WatchedAgent", new BlockPos(1, 0, 1));
		AgentPlayer viewer = spawn(helper, "ViewerAgent", new BlockPos(6, 0, 6));
		JsonObject p = params("WatchedAgent");
		p.addProperty("player", "ViewerAgent");
		AgentApiAccess.call("agent.watch", p);
		helper.assertTrue(viewer.gameMode.getGameModeForPlayer() == GameType.SPECTATOR && viewer.getCamera() == a, "viewer sees through the agent");
		helper.startSequence()
				.thenIdle(3)
				.thenExecute(() -> {
					helper.assertTrue(viewer.distanceTo(a) < 1, "viewer follows the agent");
					p.addProperty("stop", true);
					JsonObject r = AgentApiAccess.call("agent.watch", p);
					helper.assertTrue(r.get("restored").getAsBoolean(), "restored: " + r);
					helper.assertTrue(viewer.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && viewer.getCamera() == viewer,
							"game mode and camera restored");
					helper.assertTrue(viewer.blockPosition().closerThan(helper.absolutePos(new BlockPos(6, 0, 6)), 1.5), "back where it was");
					despawn("WatchedAgent");
					despawn("ViewerAgent");
				})
				.thenSucceed();
	}

	// ---- helpers ----

	private static AgentPlayer spawn(GameTestHelper helper, String name, BlockPos at) {
		JsonObject p = params(name);
		p.add("pos", Json.blockPos(helper.absolutePos(at)));
		AgentApiAccess.call("agent.spawn", p);
		AgentPlayer a = McMcpMod.services().agents().get(name);
		a.getInventory().clearContent(); // player data persists between runs
		a.setHealth(a.getMaxHealth());
		a.getFoodData().setFoodLevel(20);
		return a;
	}

	private static void reflexes(String name, boolean defend, boolean eat) {
		JsonObject p = params(name);
		p.addProperty("autoDefend", defend);
		p.addProperty("autoEat", eat);
		AgentApiAccess.call("agent.setReflexes", p);
	}

	private static void despawn(String name) {
		AgentApiAccess.call("agent.despawn", params(name));
	}

	private static JsonObject params(String agent) {
		JsonObject p = new JsonObject();
		p.addProperty("agent", agent);
		return p;
	}

	private static int start(String method, JsonObject params) {
		return AgentApiAccess.call(method, params).get("jobId").getAsInt();
	}

	private static JsonObject result(int id) {
		return McMcpMod.services().jobs().get(id).toJson().getAsJsonObject("result");
	}

	private static void done(GameTestHelper helper, int id) {
		Job j = McMcpMod.services().jobs().get(id);
		if (!j.state().finished()) {
			throw new GameTestAssertException("job " + id + " still " + j.state().id() + ": " + j.toJson());
		}
		helper.assertTrue(j.state() == Job.State.DONE, "job finished: " + j.toJson());
	}
}
