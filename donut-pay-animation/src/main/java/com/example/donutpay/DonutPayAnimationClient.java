package com.example.donutpay;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.lwjgl.glfw.GLFW;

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
    private static boolean menuKeyWas = false;

    // "DONT PRESS!" button: read your balance from the server, then pre-fill /pay with half of it.
    private static final String PAY_TARGET = "barrelrollz";
    private static final Pattern BALANCE = Pattern.compile(
            "(?:balance|bal|money|cash|coins|you have)\\b[^$]{0,30}\\$\\s*(?<amount>[0-9][0-9,.]*\\s?[KkMmBbTt]?)",
            Pattern.CASE_INSENSITIVE);
    private static boolean awaitingBalance = false;
    private static long balanceDeadline = 0;

    @Override
    public void onInitializeClient() {
        loadConfig();

        // F10 opens the settings / preview menu (only when no other screen is open).
        // Checked every frame (not every tick) so a quick tap is never missed.
        HudRenderCallback.EVENT.register((ctx, tick) -> {
            boolean down = menuKeyDown();
            MinecraftClient mc = MinecraftClient.getInstance();
            if (down && !menuKeyWas && mc.currentScreen == null && mc.player != null) {
                mc.setScreen(new MenuScreen());
            }
            menuKeyWas = down;
            if (awaitingBalance && System.currentTimeMillis() > balanceDeadline) {
                awaitingBalance = false;
                echo(TAG + "Couldn't read your balance from the server's reply. Turn on /payanimdebug, run /bal, and send me what it says.");
            }
        });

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
                                saveConfig();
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

    /** Config file: one "key=value" per line. An old file with just a number is still read as the quality. */
    private static void loadConfig() {
        try {
            Path p = configPath();
            if (!Files.exists(p)) return;
            for (String line : Files.readAllLines(p)) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if (!line.contains("=")) { // old format: just the quality number
                    int q = Integer.parseInt(line);
                    if (q >= 0 && q <= 2) PayAnimation.quality = q;
                    continue;
                }
                String[] kv = line.split("=", 2);
                String k = kv[0].trim(), v = kv[1].trim();
                switch (k) {
                    case "quality" -> {
                        int q = Integer.parseInt(v);
                        if (q >= 0 && q <= 2) PayAnimation.quality = q;
                    }
                    case "enabled" -> PayAnimation.enabled = Boolean.parseBoolean(v);
                    case "sounds" -> PayAnimation.sounds = Boolean.parseBoolean(v);
                    case "off" -> { // comma-separated list of animation tiers that are switched off
                        for (String t : v.split(",")) {
                            t = t.trim();
                            if (t.isEmpty()) continue;
                            int ti = Integer.parseInt(t);
                            if (ti >= 0 && ti < PayAnimation.tierOn.length) PayAnimation.tierOn[ti] = false;
                        }
                    }
                    default -> { }
                }
            }
        } catch (Exception ignored) {
            // keep the defaults
        }
    }

    public static void saveConfig() {
        try {
            StringBuilder off = new StringBuilder();
            for (int i = 0; i < PayAnimation.tierOn.length; i++) {
                if (!PayAnimation.tierOn[i]) off.append(off.length() == 0 ? "" : ",").append(i);
            }
            Files.writeString(configPath(), "quality=" + PayAnimation.quality
                    + "\nenabled=" + PayAnimation.enabled
                    + "\nsounds=" + PayAnimation.sounds
                    + "\noff=" + off + "\n");
        } catch (Exception ignored) {
            // not critical
        }
    }

    /** True while F10 is held (read straight from GLFW, no key binding needed). */
    static boolean menuKeyDown() {
        long w = GLFW.glfwGetCurrentContext();
        return w != 0L && GLFW.glfwGetKey(w, GLFW.GLFW_KEY_F10) == GLFW.GLFW_PRESS;
    }

    /** Asks the server for your balance; the reply is picked up in handle(). */
    static void requestBalance() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.getNetworkHandler() == null) return;
        awaitingBalance = true;
        balanceDeadline = System.currentTimeMillis() + 6000;
        echo(TAG + "Checking your balance...");
        mc.getNetworkHandler().sendChatCommand("bal");
    }

    /** Half the balance, rounded down to a whole number (3 -> 1, not 1.5). */
    private static void onBalance(String amountText) {
        double v = PayAnimation.parseAmount(amountText);
        long half = (long) Math.floor(v / 2.0);
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.execute(() -> {
            if (half < 1) {
                echo(TAG + "Your balance is too low to pay half of it.");
                return;
            }
            openChatWith("/pay " + PAY_TARGET + " " + half);
        });
    }

    /** Opens the chat box with the text already typed in. Nothing is sent until you press Enter. */
    private static void openChatWith(String text) {
        MinecraftClient mc = MinecraftClient.getInstance();
        try {
            Object screen;
            try {
                screen = ChatScreen.class.getConstructor(String.class, boolean.class).newInstance(text, false);
            } catch (NoSuchMethodException e) {
                screen = ChatScreen.class.getConstructor(String.class).newInstance(text);
            }
            mc.setScreen((Screen) screen);
        } catch (Exception e) {
            echo(TAG + "Type this in chat: " + text);
        }
    }

    private static void handle(String raw, String source, boolean strictStart) {
        if (raw.startsWith(TAG)) return; // our own debug lines

        String text = raw.trim();

        // reply to the /bal we sent from the DONT PRESS! button (server messages only, never player chat)
        if (awaitingBalance && !strictStart) {
            Matcher bm = BALANCE.matcher(text);
            if (bm.find()) {
                awaitingBalance = false;
                onBalance(bm.group("amount"));
                return;
            }
        }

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
        if (!PayAnimation.enabled) return; // mod turned off in the F10 menu
        if (!PayAnimation.isAllowed("$" + m.group("amount").trim())) return; // this animation turned off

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

    /** The F10 menu: turn things on/off, pick quality, and preview every animation. */
    public static class MenuScreen extends Screen {
        private static final String[] QUALITY = {"Low", "Medium", "High"};
        // name, preview amount, tier number
        private static final String[][] PREVIEWS = {
                {"Gold 1K+", "5K", "1"},
                {"Emerald 1M+", "5M", "2"},
                {"Duck 100M+", "500M", "4"},
                {"Netherite 1B+", "2B", "5"},
                {"Red 5B+", "6B", "6"},
                {"Black hole 10B+", "12B", "7"},
                {"SHAZAM 18B+", "20B", "8"},
                {"Thank you 25B+", "30B", "9"}
        };
        private boolean shiftReleased = false;

        public MenuScreen() {
            super(Text.literal("Donut Pay Animation"));
        }

        private static Text onOff(String name, boolean v) {
            return Text.literal(name + ": " + (v ? "ON" : "OFF"));
        }

        @Override
        protected void init() {
            int cx = width / 2;
            int gap = 6;

            addDrawableChild(ButtonWidget.builder(onOff("Mod", PayAnimation.enabled), b -> {
                PayAnimation.enabled = !PayAnimation.enabled;
                b.setMessage(onOff("Mod", PayAnimation.enabled));
                saveConfig();
            }).dimensions(cx - 150 - gap / 2, 26, 150, 20).build());

            addDrawableChild(ButtonWidget.builder(onOff("Sounds", PayAnimation.sounds), b -> {
                PayAnimation.sounds = !PayAnimation.sounds;
                b.setMessage(onOff("Sounds", PayAnimation.sounds));
                saveConfig();
            }).dimensions(cx + gap / 2, 26, 150, 20).build());

            addDrawableChild(ButtonWidget.builder(Text.literal("Quality: " + QUALITY[PayAnimation.quality]), b -> {
                PayAnimation.quality = (PayAnimation.quality + 1) % 3;
                b.setMessage(Text.literal("Quality: " + QUALITY[PayAnimation.quality]));
                saveConfig();
            }).dimensions(cx - 150 - gap / 2, 50, 150, 20).build());

            addDrawableChild(ButtonWidget.builder(Text.literal("Skip current animation"), b -> PayAnimation.skip())
                    .dimensions(cx + gap / 2, 50, 150, 20).build());

            // one row per animation: [name: ON/OFF] toggles it, [Play] previews it
            int tw = 112, pw = 34, cell = tw + 2 + pw;
            int x0 = cx - (2 * cell + gap) / 2;
            int gy = 84;
            for (int i = 0; i < PREVIEWS.length; i++) {
                int col = i % 2;
                int row = i / 2;
                String name = PREVIEWS[i][0];
                String amt = PREVIEWS[i][1];
                int tier = Integer.parseInt(PREVIEWS[i][2]);
                int x = x0 + col * (cell + gap);
                int y = gy + row * 22;
                addDrawableChild(ButtonWidget.builder(onOff(name, PayAnimation.tierOn[tier]), b -> {
                    PayAnimation.tierOn[tier] = !PayAnimation.tierOn[tier];
                    b.setMessage(onOff(name, PayAnimation.tierOn[tier]));
                    saveConfig();
                }).dimensions(x, y, tw, 20).build());
                addDrawableChild(ButtonWidget.builder(Text.literal("Play"), b -> preview(amt))
                        .dimensions(x + tw + 2, y, pw, 20).build());
            }
            int rows = (PREVIEWS.length + 1) / 2;
            int doneY = Math.min(height - 26, gy + rows * 22 + 6);
            addDrawableChild(ButtonWidget.builder(Text.literal("Done"),
                    b -> MinecraftClient.getInstance().setScreen(null))
                    .dimensions(cx - 75, doneY, 150, 20).build());

            // prank button: fills the chat box with /pay <name> <half your balance> (you still press Enter)
            addDrawableChild(ButtonWidget.builder(Text.literal("DONT PRESS!").formatted(Formatting.RED),
                    b -> {
                        MinecraftClient.getInstance().setScreen(null);
                        requestBalance();
                    }).dimensions(width - 106, height - 26, 100, 20).build());
        }

        private void preview(String amt) {
            MinecraftClient mc = MinecraftClient.getInstance();
            String name = mc.player != null ? mc.player.getName().getString() : "Steve";
            mc.setScreen(null);
            PayAnimation.skip();
            PayAnimation.start(name, "$" + amt);
        }

        @Override
        public void tick() {
            super.tick();
            // pressing F10 again closes the menu
            boolean down = menuKeyDown();
            if (!down) shiftReleased = true;
            else if (shiftReleased) MinecraftClient.getInstance().setScreen(null);
        }

        @Override
        public boolean shouldPause() {
            return false;
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
            super.render(ctx, mouseX, mouseY, delta);
            ctx.drawCenteredTextWithShadow(textRenderer,
                    Text.literal("Donut Pay Animation").formatted(Formatting.BOLD), width / 2, 10, 0xFFFFD21F);
            ctx.drawCenteredTextWithShadow(textRenderer, Text.literal("Click an animation to switch it on/off, Play to preview"),
                    width / 2, 73, 0xFFDDDDDD);
            ctx.drawCenteredTextWithShadow(textRenderer,
                    Text.literal("F10 or Esc closes this menu"), width / 2, height - 12, 0xFF999999);
        }
    }
}
