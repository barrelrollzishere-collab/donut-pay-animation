package com.example.donutpay;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.Random;

/**
 * Amount-based "you got paid" animations.
 *
 *  tier 0  under $1K          pocket change   - small card + a few coins
 *  tier 1  $1K  - $999K       gold title card (small) + coin rain
 *  tier 2  $1M  - $99M        gold title card (medium) + bill rain, light screen shake
 *  tier 3  $100M - $999M      gold title card (HUGE), shards, ripples, big shake
 *  tier 4  $1B and up         rags-to-riches scene, then the HUGE gold title card
 *
 * "Gold title card" = payer's head + name, giant 3D gold amount that slams in,
 * glowing light behind it, flying gold shards, ripples along the bottom.
 */
public final class PayAnimation {

    // ------------------------------------------------------------------ state
    private static final int MAX_P = 160;
    private static final int SHARDS = 60;
    private static final long SLAM = 450; // ms into the gold card when the amount slams in

    private static long startMs = -1;
    private static long totalMs = 4000;
    private static int tier = 1;
    private static String payer = "";
    private static String amount = "";
    private static boolean flipSoundPlayed = false;
    private static boolean slamSoundPlayed = false;
    /** 0 = low, 1 = medium (default), 2 = high. Set with /payanimquality. */
    public static int quality = 1;

    // falling particles (coins / bills / confetti)
    private static final float[] rx = new float[MAX_P];
    private static final float[] rDelay = new float[MAX_P];
    private static final float[] rSpeed = new float[MAX_P];
    private static final float[] rPhase = new float[MAX_P];
    private static final int[] rSize = new int[MAX_P];
    private static final int[] rCol = new int[MAX_P];

    // gold shards flying out of the amount
    private static final float[] sAng = new float[SHARDS];
    private static
