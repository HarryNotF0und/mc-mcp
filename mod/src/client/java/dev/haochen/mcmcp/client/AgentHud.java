package dev.haochen.mcmcp.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.haochen.mcmcp.agent.AgentView;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * While the player looks through an agent's eyes (agent_watch or /spectate): the agent's hotbar
 * with the selected slot, health and food, the whole inventory (toggle with a key, default I),
 * what job it is doing and a feed of what it did: activity lines from the server (crafting,
 * chests, furnaces, jobs) and inventory changes (+4 Oak Planks, -1 Oak Log) seen here.
 */
public final class AgentHud {
	private static final ResourceLocation HOTBAR = ResourceLocation.withDefaultNamespace("hud/hotbar");
	private static final ResourceLocation SELECTION = ResourceLocation.withDefaultNamespace("hud/hotbar_selection");
	private static final long SHOW_MS = 15_000, FADE_MS = 3_000, STALE_MS = 2_000;
	private static final int FEED_LINES = 8;

	private record Line(Component text, long at) {
	}

	private static AgentView.Payload view;
	private static long receivedAt;
	private static int viewEntity = -1;
	private static long lastSeq = -1;
	private static Map<Item, Integer> lastCounts;
	private static final Deque<Line> feed = new ArrayDeque<>();
	private static boolean showInventory = true;
	private static KeyMapping toggle;

	private AgentHud() {
	}

	public static void init() {
		ClientPlayNetworking.registerGlobalReceiver(AgentView.Payload.TYPE, (payload, context) -> receive(payload));
		toggle = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.mcmcp.agent_inventory", InputConstants.Type.KEYSYM,
				GLFW.GLFW_KEY_I, "key.categories.mcmcp"));
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (toggle.consumeClick()) {
				showInventory = !showInventory;
			}
		});
		HudRenderCallback.EVENT.register((g, delta) -> render(g));
	}

	private static void receive(AgentView.Payload p) {
		long now = System.currentTimeMillis();
		boolean fresh = p.entityId() != viewEntity || now - receivedAt > 10_000;
		if (fresh) {
			// Another agent, or watching again: start the feed from here, not with old history.
			feed.clear();
			viewEntity = p.entityId();
			lastSeq = p.activity().isEmpty() ? 0 : p.activity().get(p.activity().size() - 1).seq();
			lastCounts = counts(p);
		} else {
			for (AgentView.Activity a : p.activity()) {
				if (a.seq() > lastSeq) {
					add(a.text(), now);
					lastSeq = a.seq();
				}
			}
			Map<Item, Integer> counts = counts(p);
			Component diff = diff(lastCounts, counts);
			if (diff != null) {
				add(diff, now);
			}
			lastCounts = counts;
		}
		view = p;
		receivedAt = now;
	}

	private static void add(Component text, long now) {
		feed.addLast(new Line(text, now));
		while (feed.size() > 32) {
			feed.removeFirst();
		}
	}

	private static Map<Item, Integer> counts(AgentView.Payload p) {
		Map<Item, Integer> m = new LinkedHashMap<>();
		for (ItemStack s : p.items()) {
			if (!s.isEmpty()) {
				m.merge(s.getItem(), s.getCount(), Integer::sum);
			}
		}
		return m;
	}

	/** "+4 Oak Planks  -1 Oak Log", or null when nothing changed. */
	private static Component diff(Map<Item, Integer> before, Map<Item, Integer> after) {
		MutableComponent out = Component.empty();
		boolean any = false;
		Map<Item, Integer> all = new LinkedHashMap<>(after);
		before.keySet().forEach(k -> all.putIfAbsent(k, 0));
		for (Item item : all.keySet()) {
			int d = after.getOrDefault(item, 0) - before.getOrDefault(item, 0);
			if (d == 0) {
				continue;
			}
			if (any) {
				out.append("  ");
			}
			any = true;
			out.append(Component.literal((d > 0 ? "+" : "-") + Math.abs(d) + " ").append(item.getDescription())
					.withStyle(d > 0 ? ChatFormatting.GREEN : ChatFormatting.RED));
		}
		return any ? out : null;
	}

	private static void render(GuiGraphics g) {
		Minecraft mc = Minecraft.getInstance();
		AgentView.Payload p = view;
		long now = System.currentTimeMillis();
		if (p == null || mc.getCameraEntity() == null || mc.getCameraEntity() == mc.player
				|| mc.getCameraEntity().getId() != p.entityId() || now - receivedAt > STALE_MS) {
			return;
		}
		Font font = mc.font;
		int w = g.guiWidth(), h = g.guiHeight();

		// Top left: who, what it is doing, and the feed.
		int y = 4;
		Component title = Component.translatable("mcmcp.hud.watching", p.name()).withStyle(ChatFormatting.GOLD);
		y = line(g, font, title, 4, y, 0xFF);
		Component job = p.job().isEmpty() ? Component.translatable("mcmcp.hud.idle").withStyle(ChatFormatting.GRAY)
				: Component.translatable("mcmcp.hud.job", p.job()).withStyle(ChatFormatting.AQUA);
		y = line(g, font, job, 4, y, 0xFF);
		y += 2;
		feed.removeIf(l -> now - l.at() > SHOW_MS);
		var lines = feed.stream().skip(Math.max(0, feed.size() - FEED_LINES)).toList();
		for (Line l : lines) {
			long age = now - l.at();
			int alpha = age < SHOW_MS - FADE_MS ? 0xFF : (int) Math.max(0x10, 0xFF * (SHOW_MS - age) / FADE_MS);
			y = line(g, font, l.text(), 4, y, alpha);
		}

		// Bottom: hotbar with the selected slot, offhand, health and food.
		int hx = (w - 182) / 2, hy = h - 22;
		g.blitSprite(HOTBAR, hx, hy, 182, 22);
		g.blitSprite(SELECTION, hx - 1 + Math.max(0, Math.min(8, p.selected())) * 20, hy - 1, 24, 23);
		for (int i = 0; i < 9 && i < p.items().size(); i++) {
			item(g, font, p.items().get(i), hx + 3 + i * 20, hy + 3);
		}
		if (p.items().size() > 40 && !p.items().get(40).isEmpty()) {
			g.fill(hx - 29, hy + 1, hx - 9, hy + 21, 0x90000000);
			item(g, font, p.items().get(40), hx - 27, hy + 3);
		}
		Component health = Component.literal(String.format("❤ %.0f/%.0f", p.health(), p.maxHealth()))
				.withStyle(p.health() <= 6 ? ChatFormatting.RED : ChatFormatting.WHITE);
		Component food = Component.translatable("mcmcp.hud.food", p.food())
				.withStyle(p.food() <= 6 ? ChatFormatting.RED : ChatFormatting.WHITE);
		g.drawString(font, health, hx + 1, hy - 10, 0xFFFFFFFF, true);
		g.drawString(font, food, hx + 181 - font.width(food), hy - 10, 0xFFFFFFFF, true);

		// Right: the whole inventory (armor, then the three main rows).
		if (showInventory && p.items().size() >= 40) {
			int cols = 9, size = 18;
			int pw = cols * size + 6, ph = 4 * size + 18;
			int px = w - pw - 4, py = Math.max(4, (h - ph) / 2 - 20);
			g.fill(px, py, px + pw, py + ph, 0x90000000);
			g.drawString(font, Component.translatable("mcmcp.hud.inventory", toggle.getTranslatedKeyMessage()), px + 3, py + 3, 0xFFC0C0C0, false);
			int sy = py + 13;
			for (int i = 0; i < 4; i++) { // head, chest, legs, feet
				slot(g, font, p.items().get(39 - i), px + 3 + i * size, sy);
			}
			for (int row = 0; row < 3; row++) {
				for (int col = 0; col < cols; col++) {
					slot(g, font, p.items().get(9 + row * cols + col), px + 3 + col * size, sy + (row + 1) * size + 1);
				}
			}
		}
	}

	private static int line(GuiGraphics g, Font font, Component text, int x, int y, int alpha) {
		int tw = font.width(text);
		g.fill(x - 2, y - 1, x + tw + 2, y + 9, (alpha * 0x60 / 0xFF) << 24);
		g.drawString(font, text, x, y, (alpha << 24) | 0xFFFFFF, true);
		return y + 10;
	}

	private static void slot(GuiGraphics g, Font font, ItemStack s, int x, int y) {
		g.fill(x, y, x + 17, y + 17, 0x60808080);
		item(g, font, s, x, y);
	}

	private static void item(GuiGraphics g, Font font, ItemStack s, int x, int y) {
		if (!s.isEmpty()) {
			g.renderItem(s, x, y);
			g.renderItemDecorations(font, s, x, y);
		}
	}
}
