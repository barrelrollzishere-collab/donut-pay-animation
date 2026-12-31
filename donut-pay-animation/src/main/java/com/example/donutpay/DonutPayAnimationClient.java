package com.example.donutpay;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client-side only. Reads incoming chat/action-bar text, and when it sees
 * "<name> paid you $<amount>" it plays a HUD animation. It never sends
 * anything to the server and doesn't touch payments.
 */
public class DonutPayAnimationClient implements ClientModInitializer {

    // Matches e.g. "Steve paid you $2.5M" / "Steve paid you $1,500"
    private static final Pattern PAID_YOU = Pattern.compile(
            "(?<name>[A-Za-z0-9_.*]{3,17})\\s+paid\\s+you\\s+\\$(?<amount>[0-9][0-9,.]*\\s?[KkMmBbTt]?)",
            Pattern.CASE_INSENSITIVE);

    private static long lastTriggerMs = 0;

    @Override
    public void onInitializeClient() {
        // Normal chat-line system messages and action-bar messages both arrive here.
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> handle(message.getString()));

        HudRenderCallback.EVENT.register(PayAnimation::render);

        // /payanimtest [amount]  e.g. /payanimtest 500  /payanimtest 5M  /payanimtest 1B
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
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
                                }))));
    }

    private static void handle(String raw) {
        // lookingAt() = the message must START with "<name> paid you $...", so a player
        // typing "hey Steve paid you $5" in public chat (which starts with their name/prefix) won't match.
        Matcher m = PAID_YOU.matcher(raw.trim());
        if (!m.lookingAt()) return;

        // Don't double-fire when the server sends both chat + action bar.
        long now = System.currentTimeMillis();
        if (now - lastTriggerMs < 1500) return;
        lastTriggerMs = now;

        MinecraftClient.getInstance().execute(() ->
                PayAnimation.start(m.group("name"), "$" + m.group("amount").trim()));
    }
}
