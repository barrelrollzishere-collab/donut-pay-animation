package com.example.donutpay;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

public final class DonutPayClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        HudElementRegistry.addLast(
            Identifier.of("donutpay", "pay_animation"),
            PayAnimation::render
        );

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                ClientCommandManager.literal("payanim")
                    .then(ClientCommandManager.argument("payer", StringArgumentType.word())
                        .then(ClientCommandManager.argument("amount", StringArgumentType.word())
                            .executes(context -> {
                                String payer = StringArgumentType.getString(context, "payer");
                                String amount = StringArgumentType.getString(context, "amount");
                                PayAnimation.start(payer, amount);
                                context.getSource().sendFeedback(
                                    Text.literal("Previewed payment animation for " + payer + ": " + amount)
                                );
                                return 1;
                            })
                        )
                    )
            )
        );
    }
}
