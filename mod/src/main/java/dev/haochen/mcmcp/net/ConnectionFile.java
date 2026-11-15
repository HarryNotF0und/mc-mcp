package dev.haochen.mcmcp.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.haochen.mcmcp.McMcpMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * {@code ~/.mcmcp/connection.json}: where the running mod listens and its token, so a local
 * bridge started without {@code MCMCP_TOKEN} can find it (decisions D33). The file is readable
 * by the same OS user that can already read {@code config/mcmcp.json}.
 */
public final class ConnectionFile {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private ConnectionFile() {
	}

	public static Path path() {
		return Path.of(System.getProperty("user.home"), ".mcmcp", "connection.json");
	}

	/** Writes the file for a server listening on {@code host:port}. Failures are only logged. */
	public static void write(String host, int port, String token, Path gameDir) {
		String connectHost = host == null || host.isBlank() || host.equals("0.0.0.0") || host.equals("::")
				? "127.0.0.1" : host;
		if (connectHost.contains(":") && !connectHost.startsWith("[")) {
			connectHost = "[" + connectHost + "]";
		}
		JsonObject json = new JsonObject();
		json.addProperty("format", "mcmcp.connection/1");
		json.addProperty("url", "ws://" + connectHost + ":" + port);
		json.addProperty("token", token);
		json.addProperty("gameDir", gameDir.toAbsolutePath().toString());
		json.addProperty("pid", ProcessHandle.current().pid());
		Path file = path();
		try {
			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling("connection.json.tmp");
			Files.writeString(tmp, GSON.toJson(json), StandardCharsets.UTF_8);
			Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			McMcpMod.LOGGER.warn("Could not write {}", file, e);
		}
	}

	/** Deletes the file if it still describes this server (another game may have taken it over). */
	public static void clear(String token) {
		Path file = path();
		try {
			if (!Files.exists(file)) {
				return;
			}
			JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
			if (json.has("token") && token.equals(json.get("token").getAsString())) {
				Files.deleteIfExists(file);
			}
		} catch (IOException | RuntimeException e) {
			McMcpMod.LOGGER.warn("Could not clean up {}", file, e);
		}
	}
}
