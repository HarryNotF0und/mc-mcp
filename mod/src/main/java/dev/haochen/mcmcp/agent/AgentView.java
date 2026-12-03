package dev.haochen.mcmcp.agent;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What a player spectating an agent sees of it (sent to players whose camera is an agent, both
 * with agent_watch and vanilla /spectate): health, food, the selected slot, the whole inventory,
 * the job it is doing and a feed of what it did (crafting, chests, furnaces...). Drawn by the
 * client HUD (mod installed on the client); without the mod on the client nothing is sent.
 */
public final class AgentView {
	private AgentView() {
	}

	/** One line of the activity feed. */
	public record Activity(long seq, Component text) {
	}

	public record Payload(int entityId, String name, float health, float maxHealth, int food, int selected,
						  List<ItemStack> items, String job, List<Activity> activity) implements CustomPacketPayload {
		public static final Type<Payload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("mcmcp", "agent_view"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Payload> CODEC = StreamCodec.of(Payload::write, Payload::read);

		private static void write(RegistryFriendlyByteBuf buf, Payload p) {
			buf.writeVarInt(p.entityId);
			buf.writeUtf(p.name);
			buf.writeFloat(p.health);
			buf.writeFloat(p.maxHealth);
			buf.writeVarInt(p.food);
			buf.writeVarInt(p.selected);
			buf.writeVarInt(p.items.size());
			for (ItemStack s : p.items) {
				ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, s);
			}
			buf.writeUtf(p.job);
			buf.writeVarInt(p.activity.size());
			for (Activity a : p.activity) {
				buf.writeVarLong(a.seq());
				ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, a.text());
			}
		}

		private static Payload read(RegistryFriendlyByteBuf buf) {
			int id = buf.readVarInt();
			String name = buf.readUtf();
			float health = buf.readFloat(), max = buf.readFloat();
			int food = buf.readVarInt(), selected = buf.readVarInt();
			int n = buf.readVarInt();
			List<ItemStack> items = new ArrayList<>(n);
			for (int i = 0; i < n; i++) {
				items.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
			}
			String job = buf.readUtf();
			int m = buf.readVarInt();
			List<Activity> activity = new ArrayList<>(m);
			for (int i = 0; i < m; i++) {
				activity.add(new Activity(buf.readVarLong(), ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf)));
			}
			return new Payload(id, name, health, max, food, selected, items, job, activity);
		}

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** Common init: the payload type must be known on both sides. */
	public static void register() {
		PayloadTypeRegistry.playS2C().register(Payload.TYPE, Payload.CODEC);
	}

	/** Every few ticks: send each spectator the agent they are looking through. */
	public static void tick(MinecraftServer server, AgentManager agents) {
		if (server.getTickCount() % 4 != 0) {
			return;
		}
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			if (!(p instanceof AgentPlayer) && p.getCamera() instanceof AgentPlayer a && ServerPlayNetworking.canSend(p, Payload.TYPE)) {
				ServerPlayNetworking.send(p, payload(a, agents));
			}
		}
	}

	private static Payload payload(AgentPlayer a, AgentManager agents) {
		var inv = a.getInventory();
		List<ItemStack> items = new ArrayList<>(41);
		items.addAll(inv.items);   // 0-8 hotbar, 9-35 main
		items.addAll(inv.armor);   // 36-39 feet, legs, chest, head
		items.addAll(inv.offhand); // 40
		AgentJob job = agents.job(a);
		return new Payload(a.getId(), a.getGameProfile().getName(), a.getHealth(), a.getMaxHealth(),
				a.getFoodData().getFoodLevel(), inv.selected, items, job == null ? "" : job.label(), a.activity(12));
	}

	/** "4 × Oak Planks, 1 × Stick" with the client's own item names. */
	public static Component items(Map<Item, Integer> counts) {
		var out = Component.empty();
		boolean first = true;
		for (var e : counts.entrySet()) {
			if (!first) {
				out.append(", ");
			}
			first = false;
			out.append(e.getValue() + " × ").append(e.getKey().getDescription());
		}
		return out;
	}

	public static Component items(Item item, int count) {
		return items(Map.of(item, count));
	}
}
