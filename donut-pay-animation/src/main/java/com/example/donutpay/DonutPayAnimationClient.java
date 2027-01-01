package com.example.donutpay;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client-side only. Reads incoming chat/action-bar text, and when it sees
 * "<name> paid you $<amount>" it plays a HUD animation. It never sends
 * anything to the server and doesn't touch payments.
 *
 * Debug: /payanimdebug toggles echoing of every message that mentions "paid"
 * or "$" so you can see exactly what the server sends and whether it matched.
 */
public class DonutPayAnimationClient implements ClientModInitializer {

    // Matches e.g. "Steve paid you $2.5M" / "Steve paid you $ 1,500" / "Steve paid you $1.2B"
    private static final Pattern PAID_YOU = Pattern.compile(
            "(?<name>[A-Za-z0-9_.*]{3,17})\\s+paid\\s+you\\s+\\$\\s*(?<amount>[0-9][0-9,.]*\\s?[KkMmBbTt]?)",
            Pattern.CASE_INSENSITIVE);

    private static final String TAG = "[PayAnim] ";

    private static long lastTriggerMs = 0;
    private static String lastKey = "";
    private static boolean debug = false;

    @Override
    public void onInitializeClient() {
        loadQuality();

        // System messages and action-bar messages (this is how most server plugins send things).
        ClientReceiveMessageEvents.GAME.register((message, overlay) ->
                handle(message.getString(), overlay ? "actionbar" : "system", false));

        // Some servers deliver notices as player-style chat. Require the line to START with the
        // pattern so a player typing it in public chat can't fake it.
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) ->
                handle(message.getString(), "chat", true));

        HudRenderCallback.EVENT.register(PayAnimation::render);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            // /payanimtest [amount]  e.g. /payanimtest 500  /payanimtest 5M  /payanimtest 1B
            dispatcher.register(ClientCommandManager.literal("payanimtest")
                    .executes(ctx -> {
                        PayAnimation.start("TestPlayer", "$2.5M");
                        return 1;
                    })
                    .then(ClientCommandManager.argument("amount", StringArgumentType.word())
                            .executes(ctx -> {
                                PayAnimation.start("TestPlayer",
                                        "$" + StringArgumentType.getString(ctx, "amount"));
                                return 1;
                            })));

            // /payanimdebug  -> toggle message echo
            dispatcher.register(ClientCommandManager.literal("payanimdebug")
                    .executes(ctx -> {
                        debug = !debug;
                        ctx.getSource().sendFeedback(Text.literal(TAG + "debug " + (debug ? "ON" : "OFF")
                                + ". Messages mentioning 'paid' or '$' will be echoed with their match result."));
                        return 1;
                    }));

            // /payanimquality low|medium|high  -> turn effects down if the game lags
            dispatcher.register(ClientCommandManager.literal("payanimquality")
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Text.literal(TAG + "quality is "
                                + names()[PayAnimation.quality] + ". Use /payanimquality low, medium or high."));
                        return 1;
                    })
                    .then(ClientCommandManager.argument("level", StringArgumentType.word())
                            .executes(ctx -> {
                                String v = StringArgumentType.getString(ctx, "level").toLowerCase();
                                int q = switch (v) {
                                    case "low" -> 0;
                                    case "medium", "med" -> 1;
                                    case "high" -> 2;
                                    default -> -1;
                                };
                                if (q < 0) {
                                    ctx.getSource().sendFeedback(Text.literal(TAG + "use: /payanimquality low, medium or high"));
                                    return 0;
                                }
                                PayAnimation.quality = q;
                                saveQuality();
                                ctx.getSource().sendFeedback(Text.literal(TAG + "quality set to " + names()[q]));
                                return 1;
                            })));
        });
    }

    private static String[] names() {
        return new String[]{"low", "medium", "high"};
    }

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("donutpayanim.txt");
    }

    private static void loadQuality() {
        try {
            Path p = configPath();
            if (Files.exists(p)) {
                int q = Integer.parseInt(Files.readString(p).trim());
                if (q >= 0 && q <= 2) PayAnimation.quality = q;
            }
        } catch (Exception ignored) {
            // keep the default
        }
    }

    private static void saveQuality() {
        try {
            Files.writeString(configPath(), Integer.toString(PayAnimation.quality));
        } catch (Exception ignored) {
            // not critical
        }
    }

    private static void handle(String raw, String source, boolean strictStart) {
        if (raw.startsWith(TAG)) return; // our own debug lines

        String text = raw.trim();
        Matcher m = PAID_YOU.matcher(text);
        boolean found = strictStart ? m.lookingAt() : m.find();

        if (debug) {
            String lower = text.toLowerCase();
            if (lower.contains("paid") || text.contains("$")) {
                echo(TAG + source + " | " + (found ? "MATCH" : "no match") + " | " + text
                        + " | $-codepoints:" + dollarCodepoints(text));
            }
        }
        if (!found) return;

        // Ignore public chat ("Name: Bob paid you $1M" or "<Name> ...") so nobody can fake it.
        String before = text.substring(0, m.start());
        if (before.contains(":") || before.contains("<")) {
            if (debug) echo(TAG + "ignored: looks like public chat (text before the match contains ':' or '<')");
            return;
        }

        String name = m.group("name");
        String amt = "$" + m.group("amount").trim();

        // Don't double-fire when the server sends the same notice as both chat + action bar.
        // (Different payments close together are fine: they queue up and play one after another.)
        String key = name + "|" + amt;
        long now = System.currentTimeMillis();
        if (key.equals(lastKey) && now - lastTriggerMs < 1500) return;
        lastKey = key;
        lastTriggerMs = now;
        MinecraftClient.getInstance().execute(() -> PayAnimation.start(name, amt));
    }

    private static void echo(String msg) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.sendMessage(Text.literal(msg), false);
        });
    }

    /** Shows the unicode value of each '$'-like character, in case the server uses a look-alike. */
    private static String dollarCodepoints(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '$' || c == '\uFF04' || c == '\uFE69' || c == '\uD83D') {
                sb.append("U+").append(Integer.toHexString(c).toUpperCase()).append(' ');
            }
        }
        return sb.length() == 0 ? "none" : sb.toString().trim();
    }
}
