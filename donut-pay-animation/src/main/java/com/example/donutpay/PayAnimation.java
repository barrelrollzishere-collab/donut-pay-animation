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

import java.util.ArrayDeque;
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

    /** Payments waiting for the current animation to finish (name, amount). */
    private static final ArrayDeque<String[]> QUEUE = new ArrayDeque<>();

    private static long startMs = -1;
    private static long totalMs = 4000;
    private static int tier = 1;
    private static String payer = "";
    private static String amount = "";
    private static boolean flipSoundPlayed = false;
    private static boolean slamSoundPlayed = false;
    private static int lastTick = -1;
    private static boolean toll1 = false, toll2 = false, whiteSound = false;
    private static long lastClickMs = 0;
    private static int tyFlags = 0;
    /** 0 = low, 1 = medium (default), 2 = high. Set with /payanimquality. */
    public static int quality = 1;
    /** Master switch for real payments (set from the Right Shift menu). */
    public static boolean enabled = true;
    /** Animation sounds on/off (set from the Right Shift menu). */
    public static boolean sounds = true;

    /** Per-animation switches, indexed by tier (1 gold, 2 emerald, 4 duck, 5 netherite, 6 roulette, 7 black hole, 8 shazam). */
    public static final boolean[] tierOn = {true, true, true, true, true, true, true, true, true, true};

    /** False if this payment's animation has been switched off in the menu. */
    public static boolean isAllowed(String amt) {
        int t = tierOf(parseAmount(amt));
        return t == 0 || t >= tierOn.length || tierOn[t];
    }

    /** Stops whatever is playing and clears the queue. */
    public static void skip() {
        startMs = -1;
        QUEUE.clear();
    }

    // falling particles (coins / bills / confetti)
    private static final float[] rx = new float[MAX_P];
    private static final float[] rDelay = new float[MAX_P];
    private static final float[] rSpeed = new float[MAX_P];
    private static final float[] rPhase = new float[MAX_P];
    private static final int[] rSize = new int[MAX_P];
    private static final int[] rCol = new int[MAX_P];

    // gold shards flying out of the amount
    private static final float[] sAng = new float[SHARDS];
    private static final float[] sSpeed = new float[SHARDS];
    private static final float[] sPhase = new float[SHARDS];
    private static final int[] sSize = new int[SHARDS];

    // screen-crack geometry (normalized, relative to the impact point)
    private static final ArrayList<float[]> CRACKS = new ArrayList<>();
    private static final ArrayList<Integer> CRACK_OWNER = new ArrayList<>();
    private static final float[][] WEDGE = new float[14][6];
    private static final float[] WEDGE_A = new float[14];

    private static final int[] CONFETTI = {0xFF5555, 0x55FF55, 0x5599FF, 0xFFFF55, 0xFF55FF, 0x55FFFF, 0xFFAA00};

    // ------------------------------------------------------------ pixel sprites
    // legend: b beanie  s skin  d beard  c ragged coat  r patch  p ragged pants  o shoes
    //         h hair  y shades  w shirt  t tie  g gold  C suit  P suit pants
    // Big (32x44) detailed sprite for the rags-to-riches scene. The head area
    // (cols 8-23, rows 0-15) is left empty: YOUR skin face is drawn there.
    private static final int SPR_W = 32, SPR_H = 44;
    private static final String[] RAGGED = buildPoor();
    private static final String[] RICH = buildRich();

    private static char[][] blank() {
        char[][] g = new char[SPR_H][SPR_W];
        for (char[] row : g) for (int i = 0; i < SPR_W; i++) row[i] = '.';
        return g;
    }

    private static void rect(char[][] g, int c0, int r0, int c1, int r1, char ch) {
        for (int r = r0; r <= r1; r++)
            for (int c = c0; c <= c1; c++)
                if (r >= 0 && r < SPR_H && c >= 0 && c < SPR_W) g[r][c] = ch;
    }

    private static void dot(char[][] g, int c, int r, char ch) { rect(g, c, r, c, r, ch); }

    private static String[] rowsOf(char[][] g) {
        String[] out = new String[SPR_H];
        for (int r = 0; r < SPR_H; r++) out[r] = new String(g[r]);
        return out;
    }

    private static void ell(char[][] g, int cx, int cy, int rx, int ry, char ch) {
        for (int r = cy - ry; r <= cy + ry; r++)
            for (int c = cx - rx; c <= cx + rx; c++) {
                float dx = (c - cx) / (float) rx, dy = (r - cy) / (float) ry;
                if (dx * dx + dy * dy <= 1f && r >= 0 && r < SPR_H && c >= 0 && c < SPR_W) g[r][c] = ch;
            }
    }

    /** Shared duck body: head, bill, eyes, wings, belly, legs. {@code feet} is the foot colour. */
    private static void duckBase(char[][] g, char feet, char feetDark) {
        // legs + webbed feet
        rect(g, 10, 36, 12, 39, feet);
        rect(g, 19, 36, 21, 39, feet);
        rect(g, 7, 40, 14, 43, feet);
        rect(g, 17, 40, 24, 43, feet);
        for (int c = 7; c <= 14; c += 2) g[43][c] = '.';
        for (int c = 18; c <= 24; c += 2) g[43][c] = '.';
        rect(g, 7, 42, 14, 42, feetDark);
        rect(g, 17, 42, 24, 42, feetDark);
        // body
        ell(g, 16, 27, 11, 10, 'Y');
        ell(g, 16, 31, 9, 6, 'A');
        ell(g, 16, 28, 7, 7, 'a');
        // wings
        ell(g, 5, 26, 3, 7, 'A');
        ell(g, 27, 26, 3, 7, 'A');
        ell(g, 4, 28, 2, 5, 'Y');
        ell(g, 28, 28, 2, 5, 'Y');
        // tail tuft
        rect(g, 14, 36, 17, 37, 'A');
        // head
        ell(g, 16, 9, 8, 8, 'Y');
        rect(g, 9, 11, 10, 13, 'A');
        rect(g, 22, 11, 23, 13, 'A');
        // bill
        rect(g, 11, 10, 21, 13, 'B');
        rect(g, 12, 13, 20, 14, 'X');
        dot(g, 14, 10, 'X'); dot(g, 17, 10, 'X');
        rect(g, 11, 12, 21, 12, 'X');
        // eyes
        rect(g, 11, 6, 12, 7, 'k'); rect(g, 19, 6, 20, 7, 'k');
        dot(g, 11, 6, 'w'); dot(g, 19, 6, 'w');
    }

    private static String[] buildPoor() {
        char[][] g = blank();
        duckBase(g, 'B', 'X');
        // sad brows
        dot(g, 10, 5, 'd'); dot(g, 11, 4, 'd'); dot(g, 12, 4, 'd');
        dot(g, 21, 5, 'd'); dot(g, 20, 4, 'd'); dot(g, 19, 4, 'd');
        // ragged patches on the belly
        rect(g, 11, 24, 14, 27, 'r');
        dot(g, 11, 24, 'k'); dot(g, 14, 24, 'k'); dot(g, 11, 27, 'k'); dot(g, 14, 27, 'k');
        rect(g, 19, 29, 22, 31, 'q');
        dot(g, 19, 29, 'k'); dot(g, 22, 29, 'k'); dot(g, 19, 31, 'k'); dot(g, 22, 31, 'k');
        // torn feather scruff
        for (int c = 9; c <= 23; c += 3) dot(g, c, 36, 'A');
        // red scarf
        rect(g, 9, 16, 23, 16, 'f');
        rect(g, 9, 17, 23, 17, 'F');
        rect(g, 20, 18, 22, 23, 'f');
        rect(g, 20, 19, 22, 19, 'F');
        rect(g, 20, 21, 22, 21, 'F');
        // beanie
        rect(g, 11, 0, 20, 0, 'b');
        rect(g, 9, 1, 22, 1, 'b');
        rect(g, 8, 2, 23, 3, 'b');
        for (int c = 10; c <= 22; c += 4) rect(g, c, 1, c, 3, 'N');
        for (int c = 8; c <= 23; c++) {
            g[4][c] = (c % 2 == 0) ? 'n' : 'b';
            g[5][c] = (c % 2 == 0) ? 'b' : 'n';
        }
        return rowsOf(g);
    }

    private static String[] buildRich() {
        char[][] g = blank();
        duckBase(g, 'g', 'G');
        // tuxedo jacket over the body
        ell(g, 16, 28, 9, 8, 'C');
        ell(g, 16, 27, 4, 6, 'w');
        rect(g, 7, 20, 8, 30, 'C');
        rect(g, 24, 20, 25, 30, 'C');
        rect(g, 6, 20, 6, 30, 'v');
        rect(g, 26, 20, 26, 30, 'V');
        // red bow tie
        rect(g, 12, 16, 15, 18, 't');
        rect(g, 17, 16, 20, 18, 't');
        rect(g, 15, 16, 17, 18, 'T');
        // gold chain + medallion
        int[][] ch = {{10,17},{10,18},{11,20},{12,22},{13,24},{19,24},{20,22},{21,20},{22,18},{22,17}};
        for (int[] c : ch) dot(g, c[0], c[1], 'g');
        rect(g, 14, 25, 18, 25, 'g');
        rect(g, 15, 26, 17, 28, 'g');
        dot(g, 16, 28, 'G'); dot(g, 15, 26, 'S');
        // gold belt
        rect(g, 7, 31, 25, 31, 'G');
        rect(g, 14, 31, 18, 32, 'g');
        // sunglasses
        rect(g, 9, 5, 22, 8, 'y');
        rect(g, 9, 5, 22, 5, 'k');
        dot(g, 11, 6, 'z'); dot(g, 12, 7, 'z'); dot(g, 19, 6, 'z'); dot(g, 20, 7, 'z');
        // crown
        rect(g, 9, 3, 22, 4, 'g');
        rect(g, 9, 4, 22, 4, 'G');
        rect(g, 9, 1, 10, 2, 'g'); rect(g, 13, 1, 14, 2, 'g'); rect(g, 17, 1, 18, 2, 'g'); rect(g, 21, 1, 22, 2, 'g');
        rect(g, 15, 0, 16, 2, 'g');
        dot(g, 11, 3, 'r'); dot(g, 15, 3, 'q'); dot(g, 16, 3, 'q'); dot(g, 20, 3, 'r');
        dot(g, 9, 3, 'S'); dot(g, 15, 0, 'S');
        return rowsOf(g);
    }

    // bell for the netherite intro (g gold, o dark clapper)
    private static final String[] BELL = {
            "....gggg....",
            "...gggggg...",
            "..gggggggg..",
            "..gggggggg..",
            ".gggggggggg.",
            ".gggggggggg.",
            ".gggggggggg.",
            "gggggggggggg",
            "gggggggggggg",
            "............",
            "....oooo....",
            "....oooo...."
    };
    // fallback head if the payer's skin isn't available (8x8)
    private static final String[] HEAD = {
            "hhhhhhhh",
            "hhhhhhhh",
            "hssssssh",
            "ssksskss",
            "ssssssss",
            "sssmmsss",
            "ssssssss",
            "hssssssh"
    };

    private PayAnimation() {}

    // ------------------------------------------------------------ amount parsing
    /** "2.5M" -> 2_500_000, "$1,200" -> 1200, "1B" -> 1e9. Returns 0 if unparseable. */
    public static double parseAmount(String s) {
        try {
            s = s.replace("$", "").replace(",", "").replace(" ", "").toUpperCase();
            if (s.isEmpty()) return 0;
            double mult = 1;
            char last = s.charAt(s.length() - 1);
            switch (last) {
                case 'K' -> mult = 1e3;
                case 'M' -> mult = 1e6;
                case 'B' -> mult = 1e9;
                case 'T' -> mult = 1e12;
                default -> { }
            }
            if (mult != 1) s = s.substring(0, s.length() - 1);
            return Double.parseDouble(s) * mult;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 1000 -> "1K", 1500000 -> "1.5M", 2000000000 -> "2B", 999999 -> "1M". */
    public static String shortNumber(double v) {
        String[] units = {"", "K", "M", "B", "T"};
        int u = 0;
        double x = v;
        while (u < units.length - 1 && Math.round(x * 100.0) / 100.0 >= 1000.0) {
            x /= 1000.0;
            u++;
        }
        x = Math.round(x * 100.0) / 100.0;
        String num = (x == Math.floor(x)) ? Long.toString((long) x) : Double.toString(x);
        return num + units[u];
    }

    private static int tierOf(double v) {
        if (v < 1e3) return 0;
        if (v < 1e6) return 1;
        if (v < 1e8) return 2;
        if (v < 1e9) return 4;   // $100M - $999M: homeless duck
        if (v < 5e9) return 5;   // $1B - $4.99B: netherite
        if (v < 1e10) return 6;  // $5B - $9.99B: all in on red
        if (v < 1.8e10) return 7; // $10B - $17.99B: black hole, then the payer holds the Earth
        if (v < 2.5e10) return 8; // $18B - $24.99B: SHAZAM / SHABAM!
        return 9;                 // $25B and up: thank-you letter, signing, the duck, the End loot
    }

    // ------------------------------------------------------------------- start
    /** Queue-aware entry point: plays now if idle, otherwise waits its turn. */
    public static void start(String name, String amt) {
        if (tierOf(parseAmount(amt)) == 0) return; // no animation for $999 and under
        if (startMs >= 0) {
            if (QUEUE.size() < 20) QUEUE.add(new String[]{name, amt});
            return;
        }
        begin(name, amt);
    }

    private static void begin(String name, String amt) {
        payer = name;
        amount = "$" + shortNumber(parseAmount(amt));
        tier = tierOf(parseAmount(amt));
        if (tier == 0) return; // no animation for $999 and under
        totalMs = switch (tier) {
            case 0 -> 3000;
            case 1 -> 4500;
            case 2 -> 5500;
            case 3 -> 6500;
            case 4 -> 9000;
            case 5 -> 11500;
            case 6 -> 15500;
            case 7 -> 17500;
            case 9 -> 0; // set below: depends on the length of the letter
            default -> 15500;
        };
        if (tier == 9) totalMs = thanksEnd() + TY_SIGN + TY_HAND + TY_FIN;
        startMs = System.currentTimeMillis();
        flipSoundPlayed = false;
        slamSoundPlayed = false;
        lastTick = -1;
        toll1 = false;
        toll2 = false;
        whiteSound = false;
        tyFlags = 0;

        Random r = new Random();
        for (int i = 0; i < MAX_P; i++) {
            rx[i] = r.nextFloat();
            rDelay[i] = r.nextFloat() * 1.6f;
            rSpeed[i] = 0.35f + r.nextFloat() * 0.45f;
            rPhase[i] = r.nextFloat() * 6.28f;
            rSize[i] = 3 + r.nextInt(4);
            rCol[i] = CONFETTI[r.nextInt(CONFETTI.length)];
        }
        for (int i = 0; i < SHARDS; i++) {
            sAng[i] = r.nextFloat() * 6.2832f;
            sSpeed[i] = 90f + r.nextFloat() * 260f;
            sPhase[i] = r.nextFloat() * 6.28f;
            sSize[i] = 3 + r.nextInt(7);
        }

        // cracked-glass pattern radiating from the impact point
        CRACKS.clear();
        CRACK_OWNER.clear();
        int nMain = 18;
        for (int i = 0; i < nMain; i++) {
            float ang = i * 6.2832f / nMain + (r.nextFloat() - 0.5f) * 0.25f;
            int steps = 10 + r.nextInt(8);
            float[] pts = new float[(steps + 1) * 2];
            float x = 0, y = 0;
            for (int st = 1; st <= steps; st++) {
                ang += (r.nextFloat() - 0.5f) * 0.45f;
                float len = 0.028f + r.nextFloat() * 0.03f;
                x += (float) Math.cos(ang) * len;
                y += (float) Math.sin(ang) * len;
                pts[st * 2] = x;
                pts[st * 2 + 1] = y;
                if (st % 4 == 0 && r.nextFloat() < 0.75f) {
                    float bAng = ang + (r.nextBoolean() ? -1 : 1) * (0.6f + r.nextFloat() * 0.7f);
                    int bs = 4 + r.nextInt(4);
                    float[] bp = new float[(bs + 1) * 2];
                    float bx = x, by = y;
                    bp[0] = bx;
                    bp[1] = by;
                    for (int q = 1; q <= bs; q++) {
                        bAng += (r.nextFloat() - 0.5f) * 0.5f;
                        float bl = 0.02f + r.nextFloat() * 0.02f;
                        bx += (float) Math.cos(bAng) * bl;
                        by += (float) Math.sin(bAng) * bl;
                        bp[q * 2] = bx;
                        bp[q * 2 + 1] = by;
                    }
                    CRACKS.add(bp);
                    CRACK_OWNER.add(i);
                }
            }
            CRACKS.add(pts);
            CRACK_OWNER.add(i);
        }
        for (int i = 0; i < 14; i++) {
            float a0 = i * 6.2832f / 14 + (r.nextFloat() - 0.5f) * 0.1f;
            float a1 = (i + 1) * 6.2832f / 14;
            float r1 = 0.75f + r.nextFloat() * 0.35f;
            float[] w = WEDGE[i];
            w[0] = 0; w[1] = 0;
            w[2] = (float) Math.cos(a0) * r1; w[3] = (float) Math.sin(a0) * r1;
            w[4] = (float) Math.cos(a1) * r1; w[5] = (float) Math.sin(a1) * r1;
            WEDGE_A[i] = 0.03f + r.nextFloat() * 0.09f;
        }

        switch (tier) {
            case 0 -> play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);
            case 1 -> play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.0f);
            case 2 -> play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
            case 3 -> play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 1.0f);
            case 5, 6, 7, 8, 9 -> { } // their intros start their own sounds
            default -> play(SoundEvents.ENTITY_VILLAGER_NO, 0.8f, 1.0f); // sad guy at the start
        }
    }

    private static void play(SoundEvent e, float pitch, float vol) {
        if (!sounds) return;
        MinecraftClient.getInstance().getSoundManager().play(PositionedSoundInstance.master(e, pitch, vol));
    }

    // ------------------------------------------------------------------ render
    public static void render(DrawContext ctx, RenderTickCounter tick) {
        if (startMs < 0) return;
        long elapsed = System.currentTimeMillis() - startMs;
        if (elapsed > totalMs) {
            startMs = -1;
            String[] next = QUEUE.poll(); // play the next person's payment, if any
            if (next != null) begin(next[0], next[1]);
            return;
        }

        int sw = ctx.getScaledWindowWidth();
        int sh = ctx.getScaledWindowHeight();
        TextRenderer tr = MinecraftClient.getInstance().textRenderer;

        float alpha = 1f;
        long fade = 700;
        if (elapsed > totalMs - fade) alpha = (totalMs - elapsed) / (float) fade;
        float t = elapsed / 1000f;

        switch (tier) {
            case 0 -> {
                rain(ctx, sw, sh, t, alpha, 14, 0, false);
                card(ctx, tr, sw, elapsed, alpha, "POCKET CHANGE", 0xC0C0C0, 0xAAAAAA, 150, 50);
            }
            case 1 -> {
                rain(ctx, sw, sh, t, alpha, quality == 0 ? 10 : 40, 0, false);
                titleCard(ctx, tr, sw, sh, elapsed, alpha, 1, false, GOLD);
            }
            case 2 -> {
                rain(ctx, sw, sh, t, alpha, quality == 0 ? 0 : quality == 1 ? 30 : 60, 1, true);
                titleCard(ctx, tr, sw, sh, elapsed, alpha, 2, true, EMERALD);
            }
            case 3 -> titleCard(ctx, tr, sw, sh, elapsed, alpha, 3, true, GOLD);
            case 5 -> netheriteIntro(ctx, tr, sw, sh, elapsed, alpha);
            case 6 -> casinoIntro(ctx, tr, sw, sh, elapsed, alpha);
            case 7 -> blackHoleIntro(ctx, tr, sw, sh, elapsed, alpha);
            case 8 -> shazamIntro(ctx, tr, sw, sh, elapsed, alpha);
            case 9 -> thankYouIntro(ctx, tr, sw, sh, elapsed, alpha);
            default -> ragsToRiches(ctx, tr, sw, sh, elapsed, alpha);
        }
    }

    // ------------------------------------------------------ themed title card
    private record Theme(int faceRgb, int hiRgb, int nearRgb, int farRgb, int outlineRgb, int glowRgb,
                         int shardLoRgb, int shardHiRgb, int captionRgb, int bgRgb) {}

    private static final Theme GOLD = new Theme(0xFFD84A, 0xFFF6C0, 0xE08A00, 0x6A3200, 0x2A1800,
            0xFFAA1E, 0xC88A10, 0xFFD84A, 0xFFF0B0, 0x180A00);
    private static final Theme EMERALD = new Theme(0x55F58A, 0xD8FFE4, 0x1FBF55, 0x063A1C, 0x03200E,
            0x30E070, 0x14902F, 0x6DFFA0, 0xC8FFD8, 0x041208);
    private static final Theme DIAMOND = new Theme(0xBFF4FF, 0xFFFFFF, 0x4FB3E8, 0x0B3A66, 0x061A33,
            0x3AA0FF, 0x2C86C8, 0xBFF4FF, 0xCFEFFF, 0x060E1E);

    // $5B and up: dark netherite with an ember-orange glow
    private static final Theme NETHERITE = new Theme(0x7A6D75, 0xC9B9C1, 0x4A4046, 0x120F11, 0x000000,
            0xFF6A1F, 0x3E363B, 0xB8A9B0, 0xE6D2C8, 0x0A0505);

    // $10B and up: all in on red, and the prize is elytras (lavender wings)
    private static final Theme ELYTRA = new Theme(0xCFC8FF, 0xFFFFFF, 0x7A5FD0, 0x1C1438, 0x0A0616,
            0x9A7CFF, 0x6A55B8, 0xE0D8FF, 0xE8E0FF, 0x0A0716);

    // $10B and up: warm white-gold text lit by an accretion disk
    private static final Theme SPACE = new Theme(0xFFE9A8, 0xFFFFFF, 0xFF9A2E, 0x3A1200, 0x000000,
            0xFF8A2E, 0xC86A10, 0xFFD890, 0xFFE9C8, 0x000000);

    // $50B and up: gold + red "lightning" theme, and a white/red one for the big SHABAM! letters
    private static final Theme SHAZAM = new Theme(0xFFE066, 0xFFFFFF, 0xE0201A, 0x5A0000, 0x2A0000,
            0xFFD21F, 0xC8A010, 0xFFF0A0, 0xFFE9A0, 0x1A0000);
    private static final Theme SHABAM = new Theme(0xFFFFFF, 0xFFFFFF, 0xE0201A, 0x4A0000, 0x000000,
            0xFFD21F, 0xC8A010, 0xFFF0A0, 0xFFE9A0, 0x1A0000);

    private static Item gemItem(Theme th) {
        if (th == ELYTRA) return Items.ELYTRA;
        return th == NETHERITE ? Items.NETHERITE_INGOT : th == DIAMOND ? Items.DIAMOND
                : th == EMERALD ? Items.EMERALD : Items.GOLD_INGOT;
    }

    private static Item blockItem(Theme th) {
        if (th == ELYTRA) return Items.ELYTRA;
        return th == NETHERITE ? Items.NETHERITE_BLOCK : th == DIAMOND ? Items.DIAMOND_BLOCK
                : th == EMERALD ? Items.EMERALD_BLOCK : Items.GOLD_BLOCK;
    }

    private static void titleCard(DrawContext ctx, TextRenderer tr, int sw, int sh, long e,
                                  float alpha, int level, boolean bg, Theme th) {
        if (e < 0) return;
        float t = e / 1000f;
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        int cy = (int) (sh * 0.56f);

        if (bg) ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.6f * Math.min(1f, e / 400f)), th.bgRgb()));
        flash(ctx, sw, sh, e, 0, 350, alpha, th.glowRgb(), 0.5f);

        float pulse = 0.9f + 0.1f * (float) Math.sin(t * 3f);
        glow(ctx, cx, cy, (int) (sw * (0.25f + 0.07f * level) * pulse),
                (int) (sh * (0.16f + 0.04f * level) * pulse), a, Math.min(1f, e / 500f), th.glowRgb(), quality == 0 ? 1 : quality == 1 ? 2 : 3);

        flash(ctx, sw, sh, e, SLAM, 250, alpha, 0xFFFFFF, 0.6f);
        if (th == DIAMOND || th == NETHERITE || th == ELYTRA) pillars(ctx, sw, sh, e, a, th);
        screenFx(ctx, sw, sh, e, a, level, th);
        lightning(ctx, sw, sh, e, a, level, th);

        // slam sound
        if (e >= SLAM && !slamSoundPlayed) {
            slamSoundPlayed = true;
            play(SoundEvents.BLOCK_ANVIL_LAND, 0.6f, 0.7f);
            play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        }

        // screen shake right after the slam
        float shakeAmp = level >= 3 ? 6f : level == 2 ? 3f : 0f;
        float dx = 0, dy = 0;
        if (e >= SLAM && e < SLAM + 450) {
            float k = 1f - (e - SLAM) / 450f;
            dx = (float) Math.sin(e * 0.11) * shakeAmp * k;
            dy = (float) Math.cos(e * 0.17) * shakeAmp * k;
        }
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(dx, dy);

        // measurements
        Text amountText = Text.literal(amount).formatted(Formatting.BOLD);
        int tw = Math.max(1, tr.getWidth(amountText));
        float base = level >= 3 ? 14f : level == 2 ? 11f : 7f;
        float scale = Math.min(Math.min(base, sw * 0.85f / tw), sh * 0.38f / 9f);
        float textH = 9 * scale;
        int ringY = Math.min(sh - 10, (int) (cy + textH / 2f + 30));

        // ripples along the bottom of the text
        if (t > 0.5f && quality >= 1) {
            for (int k = 0; k < (quality == 1 ? 1 : 3); k++) {
                float ph = ((t - 0.5f - k * 0.6f) % 2.4f) / 2.4f;
                if (ph < 0) continue;
                float r = ph * sw * 0.38f;
                int ra = (int) (a * (1f - ph) * 0.8f);
                for (int d = 0; d < 360; d += 8) {
                    double rad = Math.toRadians(d);
                    int x = (int) (cx + Math.cos(rad) * r);
                    int y = (int) (ringY + Math.sin(rad) * r * 0.2f);
                    ctx.fill(x, y, x + 2, y + 2, argbRgb(ra, th.shardHiRgb()));
                }
            }
        }

        // shards + flying 3D items
        float life = t - SLAM / 1000f;
        if (life > 0) {
            int n = Math.min(SHARDS, level * (quality == 0 ? 3 : quality == 1 ? 7 : 12));
            float sf = sw / 500f;
            float fadeS = Math.max(0f, 1f - life / 4.5f);
            for (int i = 0; i < n; i++) {
                float dist = sSpeed[i] * (1f - (float) Math.exp(-life * 2.2f)) * sf;
                int x = (int) (cx + Math.cos(sAng[i]) * dist);
                int y = (int) (cy + Math.sin(sAng[i]) * dist * 0.75f + 12 * life
                        + Math.sin(life * 2f + sPhase[i]) * 4f);
                int s = sSize[i];
                int ai = (int) (a * fadeS);
                ctx.fill(x, y, x + s, y + s, argbRgb(ai, th.shardHiRgb()));
            }
            if (quality >= 2 && level >= 2 && alpha > 0.35f) {
                int items = level == 2 ? 2 : 4;
                for (int i = 0; i < items; i++) {
                    float dist = (60f + sSpeed[i] * 0.9f) * (1f - (float) Math.exp(-life * 1.8f)) * sf;
                    float x = (float) (cx + Math.cos(sAng[i]) * dist);
                    float y = (float) (cy + Math.sin(sAng[i]) * dist * 0.7f + 10 * life
                            + Math.sin(life * 2.5f + sPhase[i]) * 6f);
                    float sc = 0.7f + sSize[i] / 10f * 0.8f;
                    drawItemScaled(ctx, new ItemStack(i % 3 == 0 ? blockItem(th) : gemItem(th)), x, y, sc);
                }
            }
        }

        // big 3D blocks flanking the amount (like the crystals in the reference)
        if (quality >= 1 && level >= 2 && e >= SLAM + 100 && alpha > 0.35f) {
            float bp = easeOutBack(clamp01((e - SLAM - 100) / 500f));
            float bob = (float) Math.sin(t * 2f) * 4f;
            float off = Math.min(tw * scale / 2f + 44f, sw / 2f - 30f);
            drawItemScaled(ctx, new ItemStack(blockItem(th)), cx - off, cy - 6 + bob, (2.2f + level * 0.5f) * bp);
            drawItemScaled(ctx, new ItemStack(blockItem(th)), cx + off, cy - 6 - bob, (2.2f + level * 0.5f) * bp);
        }

        // payer's head (drops in with a bounce) on a gem / coin
        int headSize = Math.min(40 + level * 12, (int) (sh * 0.16f));
        float numberTop = cy - textH / 2f;
        float headCenterY = numberTop - headSize / 2f + 6f;
        float drop = (1f - easeOutBounce(clamp01((e - 150) / 600f))) * -(sh * 0.3f);
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(cx, headCenterY + drop);
        if (th == GOLD) disc(ctx, headSize * 0.78f, th, a);
        else gem(ctx, headSize * 1.0f, headSize * 1.15f, th, a, t);
        drawHead(ctx, payer, -headSize / 2, -headSize / 2, headSize);
        ctx.getMatrices().popMatrix();

        if (e >= SLAM) {
            float np = clamp01((e - SLAM) / 300f);
            float ns = (1.2f + 0.15f * level) * easeOutBack(np);
            drawOutlined(ctx, tr, Text.literal("DOLLARS").formatted(Formatting.BOLD),
                    cx, headCenterY - headSize * 0.95f - 8, ns, 0xFFD21F, 0x3A2400, a);
        }

        // the amount: spins in like a coin, slams to full size, then gently sways in 3D
        if (e >= SLAM) {
            float sp = clamp01((e - SLAM) / 350f);
            float f = 1f + (1f - easeOutBack(sp)) * 2.2f;
            float pop = 1f + 0.03f * (float) Math.sin(t * 4f) * sp;
            float spinIn = (1f - easeOutCubic(clamp01((e - SLAM) / 900f))) * 6.2832f;
            float sway = 0.35f * (float) Math.sin(t * 1.5f) * clamp01((e - SLAM - 900) / 600f);
            drawGoldText(ctx, tr, amountText, tw, cx, cy, scale * f * pop, spinIn + sway,
                    (int) (a * Math.min(1f, sp * 3f)), th);

            // caption
            float cp = clamp01((e - SLAM - 300) / 300f);
            if (cp > 0) {
                int capY = (int) (cy + textH / 2f + 10);
                ctx.drawCenteredTextWithShadow(tr, Text.literal("PAYMENT RECEIVED"), cx, capY,
                        argbRgb((int) (a * cp), th.captionRgb()));
                ctx.drawCenteredTextWithShadow(tr, Text.literal("from " + payer), cx, capY + 11,
                        argb((int) (a * cp), 0xDD, 0xDD, 0xDD));
            }

            // glints sweeping across the text
            if (sp >= 1f) {
                for (int i = 0; i < 3; i++) {
                    float ph = (t * 0.8f + i * 0.33f) % 1f;
                    int gx = (int) (cx - tw * scale / 2f + ph * tw * scale);
                    int gy = (int) (cy + Math.sin(i * 2.1f) * textH * 0.3f);
                    int ga = (int) (a * Math.sin(ph * Math.PI));
                    ctx.fill(gx - 1, gy - 5, gx + 1, gy + 5, argb(ga, 255, 255, 255));
                    ctx.fill(gx - 5, gy - 1, gx + 5, gy + 1, argb(ga, 255, 255, 255));
                }
            }
        }

        ctx.getMatrices().popMatrix();

        // cracked-glass lines over everything
        cracks(ctx, sw, sh, e, a, level, th);
    }

    // ---------------------------------------------------- full-screen effects
    /** Color wash, vignette, light rays and glass-wedge tint: changes how the whole screen looks. */
    private static void screenFx(DrawContext ctx, int sw, int sh, long e, int a, int level, Theme th) {
        float t = e / 1000f;
        int cx = sw / 2;
        int cy = (int) (sh * 0.56f);

        float wash = clamp01((e - SLAM + 200) / 400f) * (0.10f + 0.04f * level)
                * (0.8f + 0.2f * (float) Math.sin(t * 5f));
        ctx.fill(0, 0, sw, sh, argbRgb((int) (a * wash), th.glowRgb()));

        int step = Math.max(2, Math.min(sw, sh) / 28);
        int va = (int) (a * 0.07f * clamp01(e / 500f));
        int vLayers = quality == 0 ? 2 : quality == 1 ? 4 : 8;
        for (int k = 0; k < vLayers; k++) {
            int b = (k + 1) * step * 8 / vLayers;
            ctx.fill(0, 0, sw, b, argbRgb(va, th.bgRgb()));
            ctx.fill(0, sh - b, sw, sh, argbRgb(va, th.bgRgb()));
            ctx.fill(0, b, b, sh - b, argbRgb(va, th.bgRgb()));
            ctx.fill(sw - b, b, sw, sh - b, argbRgb(va, th.bgRgb()));
        }

        if (quality >= 2 && level >= 2 && e >= SLAM) {
            float wp = clamp01((e - SLAM) / 400f);
            for (int i = 0; i < 14; i += 2) {
                float[] w = WEDGE[i];
                int col = argb((int) (a * WEDGE_A[i] * wp), 255, 255, 255);
                fillTri(ctx, cx + w[0] * sw, cy + w[1] * sh, cx + w[2] * sw, cy + w[3] * sh,
                        cx + w[4] * sw, cy + w[5] * sh, col);
            }
            float rp = clamp01((e - SLAM) / 600f);
            for (int i = 0; i < 16; i++) {
                double ang = i * 0.3927 + t * 0.15;
                float r0 = 0.08f * sw;
                float r1 = (0.35f + 0.5f * rp) * sw;
                line(ctx, (float) (cx + Math.cos(ang) * r0), (float) (cy + Math.sin(ang) * r0),
                        (float) (cx + Math.cos(ang) * r1), (float) (cy + Math.sin(ang) * r1),
                        4, argbRgb((int) (a * 0.06f * rp), th.hiRgb()), 5);
            }
        }
    }

    /** Jagged flickering bolts from the top of the screen to the impact point. */
    private static void lightning(DrawContext ctx, int sw, int sh, long e, int a, int level, Theme th) {
        if (quality == 0) return;
        boolean active = (e >= SLAM - 80 && e < SLAM + 800)
                || (level >= 3 && e > SLAM + 1500 && (e % 1800) < 200);
        if (!active) return;
        Random r = new Random((e / 70) * 7919L + 13);
        int bolts = quality == 1 ? 1 : (level >= 3 ? 3 : 2);
        int cx = sw / 2;
        int cy = (int) (sh * 0.56f);
        for (int b = 0; b < bolts; b++) {
            float x = r.nextFloat() * sw;
            float tx = cx + (r.nextFloat() - 0.5f) * sw * 0.4f;
            float ty = cy + (r.nextFloat() - 0.5f) * sh * 0.2f;
            int segs = 14;
            float px = x, py = 0;
            for (int s = 1; s <= segs; s++) {
                float f = s / (float) segs;
                float nx = x + (tx - x) * f + (s == segs ? 0 : (r.nextFloat() - 0.5f) * sw * 0.08f);
                float ny = ty * f;
                line(ctx, px, py, nx, ny, 7, argbRgb((int) (a * 0.35f), th.glowRgb()), 5);
                line(ctx, px, py, nx, ny, 2, argb((int) (a * 0.95f), 255, 255, 255), 2);
                px = nx;
                py = ny;
            }
        }
    }

    /** Glass cracks growing out of the impact point. */
    private static void cracks(DrawContext ctx, int sw, int sh, long e, int a, int level, Theme th) {
        if (e < SLAM) return;
        float p = easeOutCubic(clamp01((e - SLAM) / 600f));
        int mains = quality == 0 ? 0 : quality == 1 ? 6 : (level >= 3 ? 14 : level == 2 ? 10 : 6);
        int cx = sw / 2;
        int cy = (int) (sh * 0.56f);
        for (int i = 0; i < CRACKS.size(); i++) {
            if (CRACK_OWNER.get(i) >= mains) continue;
            float[] pts = CRACKS.get(i);
            int segs = pts.length / 2 - 1;
            float vis = p * segs;
            for (int s = 0; s < segs && s < vis; s++) {
                float f = Math.min(1f, vis - s);
                float x0 = cx + pts[s * 2] * sw;
                float y0 = cy + pts[s * 2 + 1] * sh;
                float x1 = x0 + (cx + pts[s * 2 + 2] * sw - x0) * f;
                float y1 = y0 + (cy + pts[s * 2 + 3] * sh - y0) * f;
                if (quality >= 2 && level >= 2) line(ctx, x0, y0, x1, y1, 6, argbRgb((int) (a * 0.20f), th.glowRgb()), 6);
                line(ctx, x0, y0, x1, y1, 2, argb((int) (a * 0.95f), 255, 255, 255), 2);
            }
        }
    }

    /** A line as a single rotated rectangle (1 draw call instead of dozens). */
    private static void line(DrawContext ctx, float x0, float y0, float x1, float y1,
                             int size, int color, int step) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.5f) return;
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(x0, y0);
        ctx.getMatrices().rotate((float) Math.atan2(dy, dx));
        ctx.fill(0, -size / 2, (int) Math.ceil(len), -size / 2 + size, color);
        ctx.getMatrices().popMatrix();
    }

    private static void fillTri(DrawContext ctx, float x0, float y0, float x1, float y1,
                                float x2, float y2, int color) {
        float[] xs = {x0, x1, x2};
        float[] ys = {y0, y1, y2};
        int minY = (int) Math.min(y0, Math.min(y1, y2));
        int maxY = (int) Math.max(y0, Math.max(y1, y2));
        for (int y = minY; y < maxY; y += 6) {
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (int i = 0; i < 3; i++) {
                int j = (i + 1) % 3;
                float ya = ys[i], yb = ys[j];
                if (ya == yb) continue;
                if (y >= Math.min(ya, yb) && y < Math.max(ya, yb)) {
                    float x = xs[i] + (y - ya) * (xs[j] - xs[i]) / (yb - ya);
                    lo = Math.min(lo, x);
                    hi = Math.max(hi, x);
                }
            }
            if (hi > lo) ctx.fill((int) lo, y, (int) hi, y + 6, color);
        }
    }

    /** Giant 3D text: outline, 10 layers of depth, themed face, light edge. {@code yaw} turns it in 3D. */
    private static void drawGoldText(DrawContext ctx, TextRenderer tr, Text txt, int tw,
                                     float cx, float cy, float scale, float yaw, int a, Theme th) {
        if (a <= 4) return;
        float cosY = (float) Math.cos(yaw);
        float sinY = (float) Math.sin(yaw);
        float sx = scale * cosY;
        float minSx = scale * 0.04f;
        if (Math.abs(sx) < minSx) sx = cosY < 0 ? -minSx : minSx;
        int x0 = -tw / 2;
        int y0 = -4;

        // outline
        float o = Math.max(1f, scale * 0.16f);
        for (int ox = -1; quality >= 1 && ox <= 1; ox += 2) {
            for (int oy = -1; oy <= 1; oy += 2) {
                textLayer(ctx, tr, txt, cx + ox * o, cy + oy * o, sx, scale, x0, y0,
                        argbRgb(a, th.outlineRgb()));
            }
        }
        // depth (back to front); the extrusion swings sideways as the text turns
        int layers = quality == 0 ? 3 : quality == 1 ? 5 : 7;
        float step = scale * 0.98f / layers;
        for (int layer = layers; layer >= 1; layer--) {
            float k = (layer - 1) / (float) Math.max(1, layers - 1); // 0 near the face, 1 far
            int col = lerpRgb(th.nearRgb(), th.farRgb(), k);
            textLayer(ctx, tr, txt,
                    cx + layer * step * (0.8f + 3.0f * sinY), cy + layer * step * 0.8f,
                    sx, scale, x0, y0, argbRgb(a, col));
        }
        // face + highlight
        textLayer(ctx, tr, txt, cx, cy, sx, scale, x0, y0, argbRgb(a, th.faceRgb()));
        textLayer(ctx, tr, txt, cx - scale * 0.07f, cy - scale * 0.07f, sx, scale, x0, y0,
                argbRgb((int) (a * 0.45f), th.hiRgb()));
    }

    private static void textLayer(DrawContext ctx, TextRenderer tr, Text txt, float px, float py,
                                  float scaleX, float scaleY, int x0, int y0, int color) {
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(px, py);
        ctx.getMatrices().scale(scaleX, scaleY);
        ctx.drawText(tr, txt, x0, y0, color, false);
        ctx.getMatrices().popMatrix();
    }

    private static void drawOutlined(DrawContext ctx, TextRenderer tr, Text txt, float cx, float cy,
                                     float scale, int fillRgb, int outlineRgb, int a) {
        int w = tr.getWidth(txt);
        float o = Math.max(1f, scale * 0.6f);
        float[][] offs = {{-o, 0}, {o, 0}, {0, -o}, {0, o}, {-o, -o}, {o, o}, {-o, o}, {o, -o}};
        for (float[] off : offs) {
            textLayer(ctx, tr, txt, cx + off[0], cy + off[1], scale, scale, -w / 2, -4, argbRgb(a, outlineRgb));
        }
        textLayer(ctx, tr, txt, cx, cy, scale, scale, -w / 2, -4, argbRgb(a, fillRgb));
    }

    /** A real 3D item/block icon (the game's own model), centered at x,y and scaled. */
    private static void drawItemScaled(DrawContext ctx, ItemStack stack, float x, float y, float scale) {
        if (scale <= 0.01f) return;
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(x, y);
        ctx.getMatrices().scale(scale, scale);
        ctx.drawItem(stack, -8, -8);
        ctx.getMatrices().popMatrix();
    }

    /** Faceted gem behind the head (diamond / emerald). Origin at the matrix origin. */
    private static void gem(DrawContext ctx, float w, float h, Theme th, int a, float t) {
        int H = (int) h;
        int W = (int) w;
        for (int y = -H; y < H; y += 4) {
            float f = Math.abs((float) y / H);
            int half = (int) (W * (1f - f * 0.85f));
            ctx.fill(-half, y, 0, y + 4, argbRgb((int) (a * 0.92f), th.faceRgb()));
            ctx.fill(0, y, half, y + 4, argbRgb((int) (a * 0.92f), th.nearRgb()));
        }
        // facet lines
        ctx.fill(-1, -H, 1, H, argb((int) (a * 0.6f), 255, 255, 255));
        ctx.fill(-W / 2, -H / 3, W / 2, -H / 3 + 1, argb((int) (a * 0.45f), 255, 255, 255));
        ctx.fill(-W / 2, H / 3, W / 2, H / 3 + 1, argb((int) (a * 0.3f), 255, 255, 255));
        // rainbow refraction sparkles
        for (int i = 0; i < 6; i++) {
            float hue = (t * 0.5f + i * 0.17f) % 1f;
            int r = (int) (255 * (0.5f + 0.5f * Math.sin(6.2832f * hue)));
            int g = (int) (255 * (0.5f + 0.5f * Math.sin(6.2832f * (hue + 0.33f))));
            int b = (int) (255 * (0.5f + 0.5f * Math.sin(6.2832f * (hue + 0.66f))));
            double ang = i * 1.05 + t * 0.7;
            int x = (int) (Math.cos(ang) * W * 0.55);
            int y = (int) (Math.sin(ang) * H * 0.55);
            ctx.fill(x, y, x + 4, y + 4, argb(a, r, g, b));
        }
    }

    /** Gold coin disc behind the head. */
    private static void disc(DrawContext ctx, float r, Theme th, int a) {
        int R = (int) r;
        for (int pass = 0; pass < 2; pass++) {
            int rr = pass == 0 ? R + 4 : R;
            int col = pass == 0 ? th.nearRgb() : th.faceRgb();
            for (int y = -rr; y < rr; y += 4) {
                int half = (int) Math.sqrt(Math.max(0, (double) rr * rr - (double) y * y));
                ctx.fill(-half, y, half, y + 4, argbRgb((int) (a * 0.9f), col));
            }
        }
    }

    /** Blue crystal pillars rising behind a diamond-tier card. */
    private static void pillars(DrawContext ctx, int sw, int sh, long e, int a, Theme th) {
        float[] xs = {0.04f, 0.14f, 0.24f, 0.70f, 0.80f, 0.90f};
        float[] hs = {0.55f, 0.35f, 0.70f, 0.65f, 0.40f, 0.60f};
        for (int i = 0; i < xs.length; i++) {
            float grow = easeOutCubic(clamp01((e - i * 90L) / 700f));
            int ph = (int) (hs[i] * sh * grow);
            int pw = (int) (sw * 0.06f);
            int x = (int) (xs[i] * sw);
            if (ph < 3) continue;
            ctx.fill(x, sh - ph, x + pw, sh, argbRgb((int) (a * 0.35f), th.nearRgb()));
            ctx.fill(x, sh - ph, x + Math.max(2, pw / 5), sh, argbRgb((int) (a * 0.5f), th.faceRgb()));
            ctx.fill(x, sh - ph, x + pw, sh - ph + 3, argbRgb((int) (a * 0.6f), th.hiRgb()));
        }
    }

    /** YOUR own skin face (from the tab list), else a pixel head. */
    private static void drawSelfHead(DrawContext ctx, int x, int y, int size) {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayNetworkHandler nh = mc.getNetworkHandler();
        PlayerListEntry entry = (nh != null && mc.player != null) ? nh.getPlayerListEntry(mc.player.getUuid()) : null;
        if (entry != null) {
            PlayerSkinDrawer.draw(ctx, entry.getSkinTextures(), x, y, size);
            return;
        }
        drawHead(ctx, "", x, y, size);
    }

    /** The payer's skin face if we can find them in the tab list, else a pixel head. */
    private static void drawHead(DrawContext ctx, String name, int x, int y, int size) {
        ClientPlayNetworkHandler nh = MinecraftClient.getInstance().getNetworkHandler();
        PlayerListEntry entry = nh == null ? null : nh.getPlayerListEntry(name);
        if (entry != null) {
            PlayerSkinDrawer.draw(ctx, entry.getSkinTextures(), x, y, size);
            return;
        }
        int cell = Math.max(1, size / 8);
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                int col = switch (HEAD[r].charAt(c)) {
                    case 'h' -> 0x3A2A1A;
                    case 's' -> 0xE0AC82;
                    case 'k' -> 0x222222;
                    case 'm' -> 0x9A4A3A;
                    default -> 0xFF00FF;
                };
                ctx.fill(x + c * cell, y + r * cell, x + (c + 1) * cell, y + (r + 1) * cell,
                        0xFF000000 | col);
            }
        }
    }

    /** Soft golden light behind the text (stacked translucent ellipses). */
    private static void glow(DrawContext ctx, int cx, int cy, int rx, int ry, int a, float ramp, int rgb, int layers) {
        for (int i = 0; i < layers; i++) {
            float k = 1f - i * 0.28f;
            int w = (int) (rx * k);
            int h = (int) (ry * k);
            if (h < 2) continue;
            int la = (int) (a * ramp * 0.12f);
            for (int y = -h; y < h; y += 6) {
                float f = (float) y / h;
                int half = (int) (w * Math.sqrt(Math.max(0f, 1f - f * f)));
                ctx.fill(cx - half, cy + y, cx + half, cy + y + 6, argbRgb(la, rgb));
            }
        }
    }

    // ------------------------------------------- tier 5: clock, bell, flash, netherite
    private static void netheriteIntro(DrawContext ctx, TextRenderer tr, int sw, int sh,
                                       long elapsed, float alpha) {
        final long TOLL1 = 3600, TOLL2 = 4500, WHITE = 5200;
        float t = elapsed / 1000f;
        int a = (int) (alpha * 255);

        if (elapsed < WHITE) {
            // dark backdrop + red pulse that speeds up
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.72f * clamp01(elapsed / 300f)), 0x050304));
            float pulse = 0.5f + 0.5f * (float) Math.sin(t * (2f + t * 2f) * 3f);
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.07f * pulse), 0xFF3A10));

            int cx = sw / 2;
            int cy = (int) (sh * 0.52f);
            int R = (int) (Math.min(sw, sh) * 0.24f);
            float shake = elapsed < TOLL1 ? 0.4f + t * 0.8f : 0f;

            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate((float) Math.sin(t * 40) * shake, (float) Math.cos(t * 37) * shake);

            // ---- ticking clock (goes away right after the first toll)
            if (elapsed < TOLL1 + 300) {
                float cf = elapsed < TOLL1 ? 1f : 1f - (elapsed - TOLL1) / 300f;
                int ca = (int) (a * cf);
                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(cx, cy);
                for (int pass = 0; pass < 2; pass++) {
                    int rr = pass == 0 ? R + 6 : R;
                    int col = pass == 0 ? 0x4A4046 : 0x1A1618;
                    for (int y = -rr; y < rr; y += 3) {
                        int half = (int) Math.sqrt(Math.max(0, (double) rr * rr - (double) y * y));
                        ctx.fill(-half, y, half, y + 3, argbRgb(ca, col));
                    }
                }
                for (int i = 0; i < 12; i++) {
                    double th = Math.toRadians(i * 30);
                    float r0 = R * 0.82f;
                    float r1 = R * 0.95f;
                    line(ctx, (float) Math.sin(th) * r0, (float) -Math.cos(th) * r0,
                            (float) Math.sin(th) * r1, (float) -Math.cos(th) * r1,
                            i % 3 == 0 ? 4 : 2, argbRgb(ca, 0xC9B9C1), 1);
                }
                // hour + minute hands rest at 12, the ember second hand ticks
                line(ctx, 0, 0, 0, -R * 0.5f, 6, argbRgb(ca, 0x8A7F86), 1);
                line(ctx, 0, 0, 0, -R * 0.75f, 4, argbRgb(ca, 0xC9B9C1), 1);
                int tick = (int) Math.min(12, elapsed / 300);
                float dtTick = Math.min(1f, (elapsed % 300) / 300f);
                float bounce = tick >= 12 ? 0f
                        : 0.1f * (float) Math.exp(-dtTick * 8f) * (float) Math.sin(dtTick * 25f);
                float ang = (float) Math.toRadians(tick * 30) + bounce;
                line(ctx, 0, 0, (float) Math.sin(ang) * R * 0.9f, (float) -Math.cos(ang) * R * 0.9f,
                        3, argbRgb(ca, 0xFF6A1F), 1);
                ctx.fill(-4, -4, 4, 4, argbRgb(ca, 0xFF6A1F));
                ctx.getMatrices().popMatrix();

                if (tick != lastTick) {
                    lastTick = tick;
                    if (tick <= 12) play(SoundEvents.BLOCK_COMPARATOR_CLICK, 1.0f + tick * 0.03f, 0.9f);
                }
            }

            // ---- bell tolls twice
            if (elapsed >= TOLL1 - 300) {
                if (elapsed >= TOLL1 && !toll1) {
                    toll1 = true;
                    play(SoundEvents.BLOCK_BELL_USE, 1.0f, 1.0f);
                    play(SoundEvents.BLOCK_BELL_RESONATE, 1.0f, 0.8f);
                }
                if (elapsed >= TOLL2 && !toll2) {
                    toll2 = true;
                    play(SoundEvents.BLOCK_BELL_USE, 0.85f, 1.2f);
                    play(SoundEvents.BLOCK_BELL_RESONATE, 0.85f, 1.0f);
                }
                long tollAt = elapsed >= TOLL2 ? TOLL2 : TOLL1;
                float bt = Math.max(0f, (elapsed - tollAt) / 1000f);
                float amp = elapsed >= TOLL2 ? 0.75f : 0.5f;
                float swing = (float) Math.sin(bt * 18f) * amp * (float) Math.exp(-bt * 2.2f);
                int px = Math.max(5, sh / 30);
                float drop = easeOutCubic(clamp01((elapsed - (TOLL1 - 300)) / 300f));
                float topY = -12 * px + (sh * 0.16f + 12 * px) * drop;

                ctx.getMatrices().pushMatrix();
                ctx.getMatrices().translate(cx, topY);
                ctx.getMatrices().rotate(swing);
                drawSprite(ctx, BELL, -6 * px, 0, px, alpha);
                ctx.getMatrices().popMatrix();

                // shockwave rings from the bell
                if (elapsed >= TOLL1) {
                    float by = topY + 6 * px;
                    for (int k = 0; k < 3; k++) {
                        float rp = bt - k * 0.25f;
                        if (rp <= 0 || rp > 1.2f) continue;
                        float rr = rp * sw * 0.55f;
                        int ra = (int) (a * (1f - rp / 1.2f) * 0.6f);
                        for (int d = 0; d < 360; d += 10) {
                            double rad = Math.toRadians(d);
                            int x = (int) (cx + Math.cos(rad) * rr);
                            int y = (int) (by + Math.sin(rad) * rr * 0.6f);
                            ctx.fill(x, y, x + 3, y + 3, argbRgb(ra, 0xFFD84A));
                        }
                    }
                }
                // DONG text
                for (long tl : new long[]{TOLL1, TOLL2}) {
                    long d = elapsed - tl;
                    if (d >= 0 && d < 500) {
                        int da = (int) (a * (1f - d / 500f));
                        drawOutlined(ctx, tr, Text.literal("DONG").formatted(Formatting.BOLD),
                                cx, sh * 0.80f, 3f + (d < 120 ? 1f : 0f), 0xFFD21F, 0x000000, da);
                    }
                }
            }
            ctx.getMatrices().popMatrix();

            // whiteout building right before the flash
            if (elapsed >= 4900) {
                float wp = clamp01((elapsed - 4900) / 300f);
                ctx.fill(0, 0, sw, sh, argb((int) (a * 0.9f * wp), 255, 255, 255));
            }
        } else {
            if (!whiteSound) {
                whiteSound = true;
                play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            }
            // the reveal: netherite card with the payer's head and the amount
            titleCard(ctx, tr, sw, sh, elapsed - WHITE, alpha, 3, true, NETHERITE);
            flash(ctx, sw, sh, elapsed, WHITE, 600, alpha, 0xFFFFFF, 1.0f);
        }
    }


    // ---------------------------------------- tier 6 ($10B+): all in on red, elytras
    private static final int POCKETS = 37;
    private static final String[] ELYTRA_L = {
            "..........jjjjjjjjjj",
            "......jjjjLLLLLLLLLj",
            "....jjLLLLLLmmmmmmmj",
            "...jLLLmmmmmmmmmmmmj",
            "..jLLmmmmmmMmmmmmmMj",
            "..jLmmmmmMmmmmmMmmMj",
            ".jLmmmmMmmmmmMmmmmMj",
            ".jmmmmmmmmMmmmmmMmMj",
            ".jmmMmmmmmmmmMmmmMj.",
            ".jmmmmmMmmmmmmmMMMj.",
            "..jmmmmmmMmmMMMMMj..",
            "..jMmmMmmmMMMMMMj...",
            "...jMMmMMMMMMMjj....",
            "....jMMMMMMjjj......",
            ".....jjMMjjj........",
            ".......jjj.........."
    };
    private static final String[] ELYTRA_R = mirror(ELYTRA_L);

    private static String[] mirror(String[] in) {
        String[] out = new String[in.length];
        for (int i = 0; i < in.length; i++) out[i] = new StringBuilder(in[i]).reverse().toString();
        return out;
    }

    private static boolean isRed(int i) { return i != 0 && i % 2 == 1; }

    private static void fillDisc(DrawContext ctx, int cx, int cy, int r, int rgb, int a, int step) {
        for (int y = -r; y < r; y += step) {
            double m = y + step / 2.0;
            int half = (int) Math.sqrt(Math.max(0.0, (double) r * r - m * m));
            ctx.fill(cx - half, cy + y, cx + half, cy + y + step, argbRgb(a, rgb));
        }
    }

    private static float wrapPi(float x) {
        return (float) (x - 2 * Math.PI * Math.floor((x + Math.PI) / (2 * Math.PI)));
    }

    private static float wheelAng(float ts) { return 6.5f * (1f - (float) Math.exp(-0.5f * ts)); }

    private static float ballFree(float ts) { return 0.6f - 13f * (1f - (float) Math.exp(-0.8f * ts)); }

    private static void casinoIntro(DrawContext ctx, TextRenderer tr, int sw, int sh,
                                    long elapsed, float alpha) {
        final long SPIN = 2200, LAND = 6800, REVEAL = 9000;
        float t = elapsed / 1000f;
        int a = (int) (alpha * 255);
        int cx = sw / 2;

        if (elapsed < REVEAL) {
            // green felt
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.93f * clamp01(elapsed / 300f)), 0x0B3D1C));
            ctx.fill(0, 0, sw, sh / 10, argbRgb((int) (a * 0.35f), 0x000000));
            ctx.fill(0, sh - sh / 10, sw, sh, argbRgb((int) (a * 0.35f), 0x000000));

            float shake = elapsed >= LAND ? 5f * (float) Math.exp(-(elapsed - LAND) / 180f) : 0f;
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate((float) Math.sin(t * 60) * shake, (float) Math.cos(t * 53) * shake);

            // ---------------- the bet: chips dropped on red, then it shrinks to a banner
            float p = easeOutCubic(clamp01((elapsed - 1800) / 600f));
            float k = Math.max(1f, sh / 270f);
            float py = sh * (0.5f + (0.16f - 0.5f) * p);
            float sc = (1f - 0.5f * p) * k;
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(cx, py);
            ctx.getMatrices().scale(sc, sc);
            ctx.fill(-62, -36, 62, 36, argbRgb(a, 0xFFFFFF));
            ctx.fill(-60, -34, 60, 34, argbRgb(a, 0xC81E1E));
            ctx.fill(-60, -34, 60, -30, argbRgb(a, 0xE84040));
            drawOutlined(ctx, tr, Text.literal("RED").formatted(Formatting.BOLD),
                    18, 0, 2.6f, 0xFFFFFF, 0x500000, a);
            for (int c = 0; c < 6; c++) {
                long d = 700 + c * 90L;
                if (elapsed < d) continue;
                float fall = 1f - easeOutBounce(clamp01((elapsed - d) / 350f));
                int cy0 = (int) (26 - c * 7 - fall * 220f);
                ctx.fill(-52, cy0, -16, cy0 + 7, argbRgb(a, 0xB88A10));
                ctx.fill(-52, cy0, -16, cy0 + 5, argbRgb(a, 0xFFC82E));
                ctx.fill(-46, cy0 + 1, -42, cy0 + 4, argbRgb(a, 0xFFFFFF));
                ctx.fill(-26, cy0 + 1, -22, cy0 + 4, argbRgb(a, 0xFFFFFF));
            }
            if (elapsed >= 1300) {
                boolean won = elapsed >= LAND;
                long base = won ? LAND : 1300;
                float pop = 1f + 1.6f * (1f - easeOutCubic(clamp01((elapsed - base) / 250f)));
                drawOutlined(ctx, tr, Text.literal(won ? "YOU WIN!" : "ALL IN").formatted(Formatting.BOLD),
                        0, -62, 4.2f * pop, won ? 0xFFD21F : 0xFFFFFF, 0x000000, a);
            }
            ctx.getMatrices().popMatrix();
            if (elapsed >= 700 && !flipSoundPlayed) {
                flipSoundPlayed = true;
                play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.0f);
            }

            // ---------------- the wheel
            float wheelIn = clamp01((elapsed - SPIN + 300) / 500f);
            if (wheelIn > 0f) {
                int wa8 = (int) (a * wheelIn);
                int cy = (int) (sh * 0.60f);
                int R = (int) (Math.min(sw, sh) * 0.25f);
                int st = quality == 0 ? 5 : 3;
                float ts = Math.max(0f, (elapsed - SPIN) / 1000f);
                float tL = (LAND - SPIN) / 1000f;
                float step = (float) (2 * Math.PI / POCKETS);

                fillDisc(ctx, cx, cy, R + 12, 0x4A2E14, wa8, st);
                fillDisc(ctx, cx, cy, R + 5, 0xD8A82A, wa8, st);
                fillDisc(ctx, cx, cy, (int) (R * 0.97f), 0x101010, wa8, st);

                float wang = wheelAng(ts);
                int pw = Math.max(3, (int) (2 * Math.PI * R * 0.77 / POCKETS) - 1);
                int r0 = (int) (R * 0.62f), r1 = (int) (R * 0.93f);
                for (int i = 0; i < POCKETS; i++) {
                    int col = i == 0 ? 0x1F9A3A : isRed(i) ? 0xC81E1E : 0x262626;
                    ctx.getMatrices().pushMatrix();
                    ctx.getMatrices().translate(cx, cy);
                    ctx.getMatrices().rotate(wang + i * step);
                    ctx.fill(r0, -pw / 2, r1, pw - pw / 2, argbRgb(wa8, col));
                    ctx.getMatrices().popMatrix();
                }
                fillDisc(ctx, cx, cy, (int) (R * 0.60f), 0x0E3A1C, wa8, st);
                fillDisc(ctx, cx, cy, (int) (R * 0.40f), 0x6B4A22, wa8, st);
                for (int q = 0; q < 4; q++) {
                    float ang = wang + q * 1.5708f;
                    line(ctx, cx + (float) Math.cos(ang) * R * 0.12f, cy + (float) Math.sin(ang) * R * 0.12f,
                            cx + (float) Math.cos(ang) * R * 0.58f, cy + (float) Math.sin(ang) * R * 0.58f,
                            3, argbRgb(wa8, 0xD8A82A), 1);
                }
                fillDisc(ctx, cx, cy, (int) (R * 0.12f), 0xFFC82E, wa8, 2);

                // ball: circles the rim, slows, drops into a red pocket
                if (elapsed >= SPIN) {
                    float freeL = ballFree(tL) - wheelAng(tL);
                    int bestK = 1;
                    float bestD = 1e9f;
                    for (int i = 1; i < POCKETS; i++) {
                        if (!isRed(i)) continue;
                        float d = Math.abs(wrapPi(i * step - freeL));
                        if (d < bestD) { bestD = d; bestK = i; }
                    }
                    float delta = wrapPi(bestK * step - freeL);
                    float s = clamp01((ts - (tL - 0.9f)) / 0.9f);
                    s = s * s * (3f - 2f * s);
                    float rel = ts >= tL ? freeL + delta
                            : (ballFree(ts) - wang) * (1f - s) + (freeL + delta) * s;
                    float ang = wang + rel;
                    float rr = R * (0.97f - 0.20f * s) + R * 0.05f * (1f - s) * (float) Math.abs(Math.sin(ts * 16f));
                    float bx = cx + (float) Math.cos(ang) * rr;
                    float by = cy + (float) Math.sin(ang) * rr;

                    float relPos = (float) (rel - 2 * Math.PI * Math.floor(rel / (2 * Math.PI)));
                    int idx = (int) ((relPos / step) + 0.5f) % POCKETS;
                    long now = System.currentTimeMillis();
                    if (idx != lastTick && ts < tL + 0.3f && now - lastClickMs > 70) {
                        play(SoundEvents.BLOCK_COMPARATOR_CLICK, 1.4f, 0.7f);
                        lastClickMs = now;
                    }
                    lastTick = idx;

                    int bs = Math.max(5, R / 11);
                    if (elapsed >= LAND) {
                        float glow = 0.5f + 0.5f * (float) Math.sin(t * 12f);
                        fillDisc(ctx, (int) bx, (int) by, bs * 3, 0xFF2020, (int) (a * 0.35f * glow), 3);
                    }
                    ctx.fill((int) bx - bs / 2 + 1, (int) by - bs / 2 + 1, (int) bx + bs / 2 + 1, (int) by + bs / 2 + 1,
                            argbRgb((int) (a * 0.5f), 0x000000));
                    ctx.fill((int) bx - bs / 2, (int) by - bs / 2, (int) bx + bs / 2, (int) by + bs / 2,
                            argbRgb(a, 0xFFFFFF));
                }

                // it lands on RED
                if (elapsed >= LAND) {
                    if (!toll1) {
                        toll1 = true;
                        play(SoundEvents.BLOCK_BELL_USE, 1.2f, 1.0f);
                        play(SoundEvents.BLOCK_BELL_RESONATE, 1.0f, 0.8f);
                    }
                    if (elapsed >= LAND + 400 && !toll2) {
                        toll2 = true;
                        play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
                    }
                    float pop = 1f + 1.2f * (1f - easeOutCubic(clamp01((elapsed - LAND) / 250f)));
                    float txs = Math.min(4f, R / (float) Math.max(1, tr.getWidth(Text.literal("RED!").formatted(Formatting.BOLD)))) * pop;
                    drawOutlined(ctx, tr, Text.literal("RED!").formatted(Formatting.BOLD),
                            cx, cy, txs, 0xFF3030, 0xFFFFFF, a);
                }
            }
            ctx.getMatrices().popMatrix();

            if (elapsed >= LAND) {
                flash(ctx, sw, sh, elapsed, LAND, 500, alpha, 0xFF2020, 0.55f);
                int n = quality == 0 ? 0 : quality == 1 ? 30 : 60;
                if (n > 0) rain(ctx, sw, sh, (elapsed - LAND) / 1000f, alpha, n, 2, false);
            }
            // whiteout into the reveal
            if (elapsed >= REVEAL - 300) {
                float wp = clamp01((elapsed - (REVEAL - 300)) / 300f);
                ctx.fill(0, 0, sw, sh, argb((int) (a * 0.95f * wp), 255, 255, 255));
            }
        } else {
            if (!whiteSound) {
                whiteSound = true;
                play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
                play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 1.0f);
            }
            long e = elapsed - REVEAL;
            float et = e / 1000f;
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.85f), 0x0A0716));

            // huge flapping elytra wings behind the card
            int wpx = Math.max(3, sw / 40);
            float flap = 0.18f + 0.30f * (float) Math.sin(et * 3.4f);
            float wy = sh * 0.46f;
            float wIn = easeOutCubic(clamp01(e / 600f));
            float wa = alpha * 0.55f * wIn;
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(cx - 6, wy);
            ctx.getMatrices().rotate(flap);
            drawSprite(ctx, ELYTRA_L, -20 * wpx, -2 * wpx, wpx, wa);
            ctx.getMatrices().popMatrix();
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(cx + 6, wy);
            ctx.getMatrices().rotate(-flap);
            drawSprite(ctx, ELYTRA_R, 0, -2 * wpx, wpx, wa);
            ctx.getMatrices().popMatrix();

            // elytras raining down
            if (quality >= 1) {
                int n = quality == 1 ? 8 : 16;
                for (int i = 0; i < n; i++) {
                    float local = et - rDelay[i] * 0.5f;
                    if (local < 0) continue;
                    float y = ((local * rSpeed[i] * 0.45f) % 1.2f) - 0.1f;
                    float x = rx[i] * sw + (float) Math.sin(local * 2f + rPhase[i]) * 14f;
                    drawItemScaled(ctx, new ItemStack(Items.ELYTRA), x, y * sh, 1.0f + rSize[i] * 0.18f);
                }
            }

            titleCard(ctx, tr, sw, sh, e, alpha, 3, true, ELYTRA);
            flash(ctx, sw, sh, elapsed, REVEAL, 600, alpha, 0xFFFFFF, 1.0f);
        }
    }


    // ------------------------- tier 7 ($10B+): black hole, then the payer holds the Earth
    private static float frac(float x) { return x - (float) Math.floor(x); }

    private static void starfield(DrawContext ctx, int sw, int sh, int count, int a, float t,
                                  float cx, float cy, long pullMs, float horizon) {
        float maxR = (float) Math.sqrt((double) sw * sw + (double) sh * sh) * 0.5f;
        for (int i = 0; i < count; i++) {
            float x = frac(i * 0.7548777f) * sw;
            float y = frac(i * 0.5698403f) * sh;
            float tw = 0.55f + 0.45f * (float) Math.sin(t * (1.5f + (i % 5) * 0.6f) + i);
            int sz = (i % 7 == 0) ? 3 : 2;
            if (pullMs >= 0) {
                float dx = x - cx, dy = y - cy;
                float r0 = (float) Math.sqrt(dx * dx + dy * dy);
                float th0 = (float) Math.atan2(dy, dx);
                float ti = clamp01(((pullMs / 1000f) - r0 / maxR * 3f) / 4f);
                float r = r0 * (float) Math.pow(1f - ti, 1.6f);
                if (r < horizon * 0.9f) continue;
                float th = th0 + ti * ti * 5f;
                x = cx + (float) Math.cos(th) * r;
                y = cy + (float) Math.sin(th) * r;
            }
            int col = (i % 4 == 0) ? 0xFFE0B0 : (i % 4 == 1) ? 0xB0C8FF : 0xFFFFFF;
            ctx.fill((int) x, (int) y, (int) x + sz, (int) y + sz, argbRgb((int) (a * tw), col));
        }
    }

    /** Glowing accretion-disk dots. far = the half behind the hole (plus its lensed halo). */
    private static void diskParticles(DrawContext ctx, int cx, int cy, float rh, float t, int n, int ps,
                                      int a, float diskIn, boolean far) {
        for (int i = 0; i < n; i++) {
            float u = frac(i * 0.6180340f);
            float rn = 1.5f + 3.2f * u * u;
            float radius = rh * rn;
            float ang = frac(i * 0.7548777f) * 6.2832f + t * 2.2f * (float) Math.pow(1.5f / rn, 1.5f);
            float sn = (float) Math.sin(ang);
            if ((sn < 0f) != far) continue;
            float cs = (float) Math.cos(ang);
            int col = u < 0.15f ? 0xFFF3D0 : u < 0.4f ? 0xFFC050 : u < 0.7f ? 0xFF7A1A : 0xC0301A;
            int pa = (int) (a * diskIn * (0.55f + 0.45f * cs));
            int x = (int) (cx + cs * radius);
            int y = (int) (cy + sn * radius * 0.26f);
            ctx.fill(x, y, x + ps, y + ps, argbRgb(pa, col));
            if (far && rn < 3.6f) {
                float lr = rh * (1.15f + 0.22f * rn);
                int lx = (int) (cx + cs * lr);
                int ly1 = (int) (cy + sn * lr);
                int ly2 = (int) (cy - sn * lr * 0.85f);
                ctx.fill(lx, ly1, lx + ps, ly1 + ps, argbRgb(pa, col));
                ctx.fill(lx, ly2, lx + ps, ly2 + ps, argbRgb(pa, col));
            }
        }
    }

    /** A spinning Earth: ocean, drifting continents, ice caps, a night-side shade and an atmosphere halo. */
    private static void earth(DrawContext ctx, int cx, int cy, int r, float spin, int a) {
        fillDisc(ctx, cx, cy, r + 7, 0x6AA8FF, (int) (a * 0.18f), 3);
        fillDisc(ctx, cx, cy, r + 3, 0x8AC0FF, (int) (a * 0.28f), 3);
        int step = Math.max(3, r / 12);
        for (int y = -r; y < r; y += step) {
            float dy = y + step / 2f;
            float half = (float) Math.sqrt(Math.max(0f, (float) r * r - dy * dy));
            if (half < 1f) continue;
            float lat = dy / r;
            int xEnd = (int) half;
            int runStart = -xEnd;
            int runCol = -1;
            for (int x = -xEnd; x < xEnd; x += step) {
                float xc = Math.min(x + step / 2f, half);
                float nx = Math.max(-1f, Math.min(1f, xc / half));
                float lon = (float) Math.asin(nx) + spin;
                float nz = (float) (Math.sin(lon * 2f + 1.3f * Math.cos(lat * 3f)) * Math.cos(lat * 2.2f + 0.7f)
                        + 0.5f * Math.sin(lon * 3.7f + lat * 4.1f));
                int col = Math.abs(lat) > 0.86f ? 0xF2F8FF : nz > 0.35f ? 0x3C9A46 : 0x1E5AA8;
                if ((xc * 0.7f + dy * 0.5f) / r > 0.5f) col = lerpRgb(col, 0x000000, 0.45f);
                if (col != runCol) {
                    if (runCol >= 0) {
                        ctx.fill(cx + runStart, cy + y, cx + x, cy + y + step, argbRgb(a, runCol));
                    }
                    runCol = col;
                    runStart = x;
                }
            }
            if (runCol >= 0) ctx.fill(cx + runStart, cy + y, cx + xEnd, cy + y + step, argbRgb(a, runCol));
        }
    }

    /** One flat elliptical ring of the accretion disk. mode 0 = all, 1 = far (upper) half, 2 = near (lower) half. */
    private static void ringBand(DrawContext ctx, int cx, int cy, float rxO, float rxI, float ratio,
                                 int rgb, int a, int step, int mode) {
        float ryO = rxO * ratio;
        float ryI = rxI * ratio;
        for (int y = (int) -ryO; y < ryO; y += step) {
            float m = y + step / 2f;
            if (mode == 1 && m >= 0f) continue;
            if (mode == 2 && m < 0f) continue;
            float xo = rxO * (float) Math.sqrt(Math.max(0f, 1f - (m * m) / (ryO * ryO)));
            float xi = Math.abs(m) < ryI ? rxI * (float) Math.sqrt(Math.max(0f, 1f - (m * m) / (ryI * ryI))) : 0f;
            if (xo < 1f) continue;
            if (xi > 0f) {
                ctx.fill((int) (cx - xo), cy + y, (int) (cx - xi), cy + y + step, argbRgb(a, rgb));
                ctx.fill((int) (cx + xi), cy + y, (int) (cx + xo), cy + y + step, argbRgb(a, rgb));
            } else {
                ctx.fill((int) (cx - xo), cy + y, (int) (cx + xo), cy + y + step, argbRgb(a, rgb));
            }
        }
    }

    private static final float[] BAND_EDGE = {4.6f, 3.8f, 3.1f, 2.5f, 2.0f, 1.6f, 1.25f};
    private static final int[] BAND_COL = {0x4A0F06, 0x7A1E08, 0xB23A0C, 0xE8701A, 0xFFB030, 0xFFF0C0};

    private static void diskBands(DrawContext ctx, int cx, int cy, float rh, int a, float diskIn, int mode) {
        int step = quality == 0 ? 4 : 3;
        for (int j = 0; j < BAND_COL.length; j++) {
            ringBand(ctx, cx, cy, rh * BAND_EDGE[j], rh * BAND_EDGE[j + 1], 0.26f,
                    BAND_COL[j], (int) (a * 0.62f * diskIn), step, mode);
        }
    }

    /** The bright halo the hole's gravity bends over the top and under the bottom of the disk. */
    private static void lensHalo(DrawContext ctx, int cx, int cy, float rh, int ps, int a, float diskIn) {
        int dstep = quality == 0 ? 8 : 4;
        for (int d = 195; d <= 345; d += dstep) {
            double rad = Math.toRadians(d);
            for (int k = 0; k < 2; k++) {
                float rr = rh * (1.14f + 0.13f * k);
                int x = (int) (cx + Math.cos(rad) * rr);
                int y = (int) (cy + Math.sin(rad) * rr);
                ctx.fill(x, y, x + ps, y + ps, argbRgb((int) (a * diskIn * (k == 0 ? 0.95f : 0.6f)), k == 0 ? 0xFFE0A0 : 0xFF9A30));
            }
        }
        for (int d = 25; d <= 155; d += dstep) {
            double rad = Math.toRadians(d);
            int x = (int) (cx + Math.cos(rad) * rh * 1.1);
            int y = (int) (cy + Math.sin(rad) * rh * 1.1 * 0.9);
            ctx.fill(x, y, x + ps, y + ps, argbRgb((int) (a * diskIn * 0.7f), 0xFFC070));
        }
    }

    private static void blackHoleIntro(DrawContext ctx, TextRenderer tr, int sw, int sh,
                                       long elapsed, float alpha) {
        final long BH = 1500, PULL = 2500, COLLAPSE = 7500, REVEAL = 8700;
        float t = elapsed / 1000f;
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        int nStars = quality == 0 ? 60 : quality == 1 ? 110 : 170;

        if (elapsed < REVEAL) {
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.96f * clamp01(elapsed / 700f)), 0x000004));
            int cy = (int) (sh * 0.5f);
            float minD = Math.min(sw, sh);
            float grow = easeOutCubic(clamp01((elapsed - BH) / 2500f));
            float rh = minD * 0.12f * grow * (1f + 0.35f * clamp01((elapsed - 4000) / 3500f));
            float shrink = 1f;
            if (elapsed >= COLLAPSE) {
                float q = clamp01((elapsed - COLLAPSE) / 700f);
                shrink = 1f - q * q * q;
            }
            rh *= shrink;

            float amp = elapsed < BH ? 0f : 0.3f + 2.5f * clamp01((elapsed - BH) / 6000f);
            if (elapsed >= COLLAPSE + 700) amp = 0f;
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate((float) Math.sin(t * 47) * amp, (float) Math.cos(t * 41) * amp);

            int starA = (int) (a * (1f - clamp01((elapsed - COLLAPSE) / 500f)));
            starfield(ctx, sw, sh, nStars, starA, t, cx, cy, elapsed >= PULL ? elapsed - PULL : -1, rh);

            if (rh > 1f) {
                float diskIn = clamp01((elapsed - 2200) / 1500f) * shrink;
                int n = quality == 0 ? 80 : quality == 1 ? 160 : 280;
                int ps = Math.max(2, sh / 150);
                glow(ctx, cx, cy, (int) (rh * 5.2f), (int) (rh * 2.2f), (int) (a * 0.5f * diskIn), 1f,
                        0xFF7A1A, quality == 0 ? 1 : 3);
                diskBands(ctx, cx, cy, rh, a, diskIn, 1);
                diskParticles(ctx, cx, cy, rh, t, n, ps, a, diskIn, true);
                lensHalo(ctx, cx, cy, rh, ps, a, diskIn);
                fillDisc(ctx, cx, cy, (int) rh, 0x000000, a, 3);
                int dstep = quality == 0 ? 15 : 8;
                for (int d = 0; d < 360; d += dstep) {
                    double rad = Math.toRadians(d);
                    int x = (int) (cx + Math.cos(rad) * rh * 1.03);
                    int y = (int) (cy + Math.sin(rad) * rh * 1.03);
                    ctx.fill(x, y, x + 2, y + 2, argbRgb((int) (a * 0.85f * clamp01(diskIn + 0.3f)), 0xFFE8B0));
                }
                diskBands(ctx, cx, cy, rh, a, diskIn, 2);
                diskParticles(ctx, cx, cy, rh, t, n, ps, a, diskIn, false);
            }
            ctx.getMatrices().popMatrix();

            // deep hum that repeats while the hole grows, one low bell when it collapses
            if (elapsed >= BH && elapsed < COLLAPSE) {
                int beat = (int) ((elapsed - BH) / 900);
                if (beat != lastTick) {
                    lastTick = beat;
                    play(SoundEvents.BLOCK_BELL_RESONATE, 0.5f, 0.7f);
                }
            }
            if (elapsed >= COLLAPSE && !toll1) {
                toll1 = true;
                play(SoundEvents.BLOCK_BELL_USE, 0.5f, 1.0f);
            }
            // a last white pinpoint before everything goes out
            if (elapsed >= COLLAPSE + 500) {
                float pp = clamp01((elapsed - (COLLAPSE + 500)) / 700f);
                int gr = (int) (14 + 40 * pp);
                glow(ctx, cx, cy, gr, gr, (int) (a * pp), 1f, 0xFFFFFF, 3);
                fillDisc(ctx, cx, cy, (int) (2 + 5 * pp), 0xFFFFFF, a, 2);
            }
        } else {
            if (!whiteSound) {
                whiteSound = true;
                play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
                play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 1.0f);
                play(SoundEvents.BLOCK_BELL_USE, 0.7f, 1.0f);
            }
            long e2 = elapsed - REVEAL;
            float et = e2 / 1000f;
            ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.95f * clamp01(e2 / 400f)), 0x02030A));
            starfield(ctx, sw, sh, nStars, (int) (a * clamp01(e2 / 800f)), t, 0, 0, -1, 0f);

            // the Earth, held up by the payer
            float rise = (1f - easeOutCubic(clamp01(e2 / 900f))) * sh * 0.7f;
            int Re = (int) (Math.min(sw, sh) * 0.19f);
            float bob = (float) Math.sin(et * 1.4f) * 3f;
            int ecy = (int) (sh * 0.34f + rise + bob);
            earth(ctx, cx, ecy, Re, et * 0.4f, a);

            int hs = Math.max(8, (int) (Re * 0.5f));
            int yFeet = (int) (sh - 6 + rise);
            int legH = (int) (hs * 1.5f);
            int torsoTop = yFeet - legH - legH;
            int headTop = torsoTop - hs;
            int aw = Math.max(4, hs / 2);
            int armTop = ecy + (int) Math.sqrt(Math.max(0.0, (double) Re * Re - (hs * 0.75) * (hs * 0.75))) + 2;
            int lx0 = cx - hs / 2 - aw, lx1 = cx - hs / 2;
            int rx0 = cx + hs / 2, rx1 = cx + hs / 2 + aw;
            // legs + shoes
            ctx.fill(cx - hs / 2, yFeet - legH, cx, yFeet, argbRgb(a, 0x2B2B9A));
            ctx.fill(cx, yFeet - legH, cx + hs / 2, yFeet, argbRgb(a, 0x24248A));
            ctx.fill(cx - hs / 2, yFeet - Math.max(2, hs / 6), cx, yFeet, argbRgb(a, 0x555555));
            ctx.fill(cx, yFeet - Math.max(2, hs / 6), cx + hs / 2, yFeet, argbRgb(a, 0x555555));
            // torso + arms raised to the globe
            ctx.fill(cx - hs / 2, torsoTop, cx + hs / 2, torsoTop + legH, argbRgb(a, 0x22A6C8));
            ctx.fill(lx0, armTop, lx1, torsoTop + hs / 2, argbRgb(a, 0x22A6C8));
            ctx.fill(rx0, armTop, rx1, torsoTop + hs / 2, argbRgb(a, 0x22A6C8));
            ctx.fill(lx0, armTop, lx1, armTop + aw, argbRgb(a, 0xE0AC82));
            ctx.fill(rx0, armTop, rx1, armTop + aw, argbRgb(a, 0xE0AC82));
            drawHead(ctx, payer, cx - hs / 2, headTop, hs);

            // the amount across the Earth
            Text amountText = Text.literal(amount).formatted(Formatting.BOLD);
            int tw = Math.max(1, tr.getWidth(amountText));
            float scale = Math.min(Math.min(14f, sw * 0.85f / tw), sh * 0.26f / 9f);
            long es = e2 - 600;
            if (es >= 0) {
                if (!slamSoundPlayed) {
                    slamSoundPlayed = true;
                    play(SoundEvents.BLOCK_ANVIL_LAND, 0.6f, 0.7f);
                }
                float sp = clamp01(es / 350f);
                float f = 1f + (1f - easeOutBack(sp)) * 2.2f;
                float pop = 1f + 0.03f * (float) Math.sin(t * 4f) * sp;
                float spinIn = (1f - easeOutCubic(clamp01(es / 900f))) * 6.2832f;
                float sway = 0.35f * (float) Math.sin(t * 1.5f) * clamp01((es - 900) / 600f);
                drawGoldText(ctx, tr, amountText, tw, cx, ecy, scale * f * pop, spinIn + sway,
                        (int) (a * Math.min(1f, sp * 3f)), SPACE);

                float cp = clamp01((es - 300) / 300f);
                if (cp > 0f) {
                    int capY = Math.max(4, (int) (sh * 0.03f));
                    ctx.drawCenteredTextWithShadow(tr, Text.literal("PAYMENT RECEIVED"), cx, capY,
                            argbRgb((int) (a * cp), SPACE.captionRgb()));
                    ctx.drawCenteredTextWithShadow(tr, Text.literal("from " + payer), cx, capY + 11,
                            argb((int) (a * cp), 0xDD, 0xDD, 0xDD));
                }
            }

            // big-bang ring + flash as the scene appears
            if (e2 < 1300) {
                float rp = easeOutCubic(e2 / 1300f);
                float rr = rp * sw * 0.75f;
                int ra = (int) (a * (1f - rp));
                for (int d = 0; d < 360; d += 6) {
                    double rad = Math.toRadians(d);
                    int x = (int) (cx + Math.cos(rad) * rr);
                    int y = (int) (sh * 0.5f + Math.sin(rad) * rr * 0.75f);
                    ctx.fill(x, y, x + 3, y + 3, argbRgb(ra, 0xFFE9A8));
                }
            }
            flash(ctx, sw, sh, elapsed, REVEAL, 800, alpha, 0xFFFFFF, 1.0f);
            if (quality >= 1) {
                rain(ctx, sw, sh, et, alpha, quality == 1 ? 25 : 50, 2, true);
            }
        }
    }


    // ------------------------ tier 8 ($50B+): "SHAZAM, this one's for you" -> SHABAM!
    private static void spikes(DrawContext ctx, int cx, int cy, float rOut, int count, int rgb, int a,
                               float rot, float halfW) {
        int segs = 8;
        for (int i = 0; i < count; i++) {
            float len = rOut * ((i % 2 == 0) ? 1f : 0.72f);
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(cx, cy);
            ctx.getMatrices().rotate(rot + i * 6.2832f / count);
            for (int k = 0; k < segs; k++) {
                float x0 = len * k / segs;
                float x1 = len * (k + 1) / segs;
                float hw = halfW * (1f - k / (float) segs);
                ctx.fill((int) x0, (int) -hw, (int) x1 + 1, (int) hw, argbRgb(a, rgb));
            }
            ctx.getMatrices().popMatrix();
        }
    }

    private static void fireball(DrawContext ctx, int cx, int cy, float rMax, long e, int a) {
        float grow = easeOutCubic(clamp01(e / 650f));
        float fade = 1f - clamp01((e - 800) / 1000f);
        if (fade <= 0f) return;
        int fa = (int) (a * fade);
        int[] cols = {0xC81E0A, 0xFF6A1F, 0xFFC030, 0xFFF0B0, 0xFFFFFF};
        float[] ks = {1f, 0.82f, 0.62f, 0.4f, 0.2f};
        float r = rMax * grow;
        for (int i = 0; i < cols.length; i++) {
            int rr = (int) (r * ks[i]);
            if (rr > 2) fillDisc(ctx, cx, cy, rr, cols[i], (int) (fa * 0.92f), Math.max(3, rr / 30));
        }
    }

    private static void bolt(DrawContext ctx, int sw, int cx, int cy, int a, long seed) {
        int segs = 9;
        float px = cx + sw * 0.08f, py = -10;
        for (int k = 1; k <= segs; k++) {
            float ny = cy * k / (float) segs;
            float nx = cx + (float) Math.sin(k * 2.3f + seed) * sw * 0.05f * (1f - k / (float) segs);
            line(ctx, px, py, nx, ny, 12, argbRgb((int) (a * 0.35f), 0xFFD21F), 1);
            line(ctx, px, py, nx, ny, 6, argbRgb(a, 0xFFE94A), 1);
            line(ctx, px, py, nx, ny, 2, argb(a, 255, 255, 255), 1);
            px = nx;
            py = ny;
        }
    }

    private static void shazamIntro(DrawContext ctx, TextRenderer tr, int sw, int sh,
                                    long elapsed, float alpha) {
        final long TYPE = 400, BOLT = 3000, EX = 3300;
        float t = elapsed / 1000f;
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        float sf = sw / 480f;
        int cyMid = (int) (sh * 0.46f);

        ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.93f * clamp01(elapsed / 300f)),
                elapsed < EX ? 0x0A0006 : 0x14000A));

        if (elapsed < EX) {
            // ---- typed line: SHAZAM, THIS ONE'S FOR YOU
            String full = "SHAZAM, THIS ONE'S FOR YOU";
            int chars = (int) Math.min(full.length(), Math.max(0L, (elapsed - TYPE) / 75));
            if (chars != lastTick) {
                lastTick = chars;
                if (chars > 0) play(SoundEvents.BLOCK_COMPARATOR_CLICK, 1.6f, 0.5f);
            }
            String shown = full.substring(0, chars);
            String cursor = ((elapsed / 250) % 2 == 0 && chars < full.length()) ? "_" : "";
            Text txt = Text.literal(shown + cursor).formatted(Formatting.BOLD);
            int fullW = Math.max(1, tr.getWidth(Text.literal(full).formatted(Formatting.BOLD)));
            float scale = Math.min(4f * Math.max(1f, sh / 270f), sw * 0.8f / fullW);
            int w = tr.getWidth(txt);
            float left = cx - fullW * scale / 2f;
            float shake = elapsed > 2000 ? (elapsed - 2000) / 1000f * 1.6f : 0f;
            drawOutlined(ctx, tr, txt, left + w * scale / 2f + (float) Math.sin(t * 60) * shake,
                    sh * 0.5f + (float) Math.cos(t * 53) * shake, scale, 0xFFD21F, 0x5A0000, a);

            // charging flashes, then the bolt
            long[] charge = {1900, 2300, 2650, 2900};
            for (long c : charge) flash(ctx, sw, sh, elapsed, c, 140, alpha, 0xFFD21F, 0.35f);
            if (elapsed >= BOLT) {
                if (!flipSoundPlayed) {
                    flipSoundPlayed = true;
                    play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.8f, 1.0f);
                }
                bolt(ctx, sw, cx, cyMid, a, elapsed / 60);
                flash(ctx, sw, sh, elapsed, BOLT, 300, alpha, 0xFFFFFF, 0.5f);
            }
        } else {
            long e = elapsed - EX;
            float et = e / 1000f;
            if (!toll1) {
                toll1 = true;
                play(SoundEvents.BLOCK_ANVIL_LAND, 0.5f, 1.0f);
                play(SoundEvents.BLOCK_BELL_USE, 0.6f, 1.0f);
                play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
                play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.6f, 1.0f);
            }
            float amp = 10f * (float) Math.exp(-e / 700f) * sf + 1.2f;
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate((float) Math.sin(e * 0.13) * amp, (float) Math.cos(e * 0.17) * amp);

            // comic starburst behind everything
            float rOut = Math.min(sw, sh) * 0.62f * easeOutBack(clamp01(e / 450f));
            int sc = quality == 0 ? 10 : 18;
            if (rOut > 4f) {
                spikes(ctx, cx, cyMid, rOut, sc, 0xFFB000, (int) (a * 0.95f), et * 0.25f, rOut * 0.16f);
                spikes(ctx, cx, cyMid, rOut * 0.72f, sc, 0xFFE94A, a, -et * 0.35f, rOut * 0.12f);
                spikes(ctx, cx, cyMid, rOut * 0.42f, sc, 0xFFF8D0, a, et * 0.5f, rOut * 0.08f);
                fillDisc(ctx, cx, cyMid, (int) (rOut * 0.16f), 0xFFFFFF, a, 3);
            }

            // the massive explosion
            fireball(ctx, cx, cyMid, Math.max(sw, sh) * 0.85f, e, a);
            for (int k = 0; k < 3; k++) {
                float rp = (et - k * 0.18f) / 1.4f;
                if (rp <= 0f || rp >= 1f) continue;
                float rr = rp * sw * 0.9f;
                int ra = (int) (a * (1f - rp) * 0.85f);
                int rc = k == 0 ? 0xFFFFFF : k == 1 ? 0xFFE94A : 0xFF8A2E;
                for (int d = 0; d < 360; d += 6) {
                    double rad = Math.toRadians(d);
                    int x = (int) (cx + Math.cos(rad) * rr);
                    int y = (int) (cyMid + Math.sin(rad) * rr);
                    ctx.fill(x, y, x + 4, y + 4, argbRgb(ra, rc));
                }
            }
            int nDebris = quality == 0 ? 40 : quality == 1 ? 90 : 160;
            int[] fire = {0xFFF0B0, 0xFFC030, 0xFF6A1F, 0xE0201A, 0x777777};
            for (int i = 0; i < nDebris; i++) {
                float ang = frac(i * 0.6180340f) * 6.2832f;
                float spd = (150f + 550f * frac(i * 0.7548777f)) * sf;
                float life = 1.4f + 1.6f * frac(i * 0.5698403f);
                if (et > life) continue;
                float x = cx + (float) Math.cos(ang) * spd * et * (1f - 0.3f * et);
                float y = cyMid + (float) Math.sin(ang) * spd * et * (1f - 0.3f * et) + 130f * sf * et * et;
                int sz = 3 + (i % 5);
                ctx.fill((int) x, (int) y, (int) x + sz, (int) y + sz,
                        argbRgb((int) (a * (1f - et / life)), fire[i % fire.length]));
            }
            if (quality >= 1) {
                for (int i = 0; i < nDebris / 4; i++) {
                    float dl = 0.3f + 0.5f * frac(i * 0.3819660f);
                    float lt = et - dl;
                    if (lt <= 0f || lt > 2.2f) continue;
                    float ang = frac(i * 0.6180340f) * 6.2832f;
                    float r0 = (40f + 220f * frac(i * 0.7548777f)) * sf;
                    int x = (int) (cx + Math.cos(ang) * r0);
                    int y = (int) (cyMid + Math.sin(ang) * r0 - lt * 40f * sf);
                    int rr = (int) ((10 + 30 * lt / 2.2f) * Math.max(1f, sf));
                    fillDisc(ctx, x, y, rr, 0x2A2A2A, (int) (a * 0.35f * (1f - lt / 2.2f)), Math.max(3, rr / 5));
                }
            }
            lightning(ctx, sw, sh, e, a, 3, SHAZAM);

            // SHABAM! slams in
            Text big = Text.literal("SHABAM!").formatted(Formatting.BOLD);
            int btw = Math.max(1, tr.getWidth(big));
            float bScale = Math.min(sw * 0.85f / btw, sh * 0.22f / 9f);
            float bf = easeOutBack(clamp01(e / 350f));
            float bSpin = (1f - easeOutCubic(clamp01(e / 700f))) * 6.2832f;
            float bWob = 1f + 0.04f * (float) Math.sin(et * 8f);
            drawGoldText(ctx, tr, big, btw, cx, sh * 0.15f, bScale * bf * bWob,
                    bSpin + 0.15f * (float) Math.sin(et * 2f), (int) (a * Math.min(1f, bf * 2f)), SHABAM);

            // the payer's head, spinning on a gold coin
            int hsz = (int) (sh * 0.25f);
            float yaw = et * 5.2f;
            float cosY = (float) Math.cos(yaw);
            float sx = Math.max(0.06f, Math.abs(cosY));
            float hp = easeOutBack(clamp01((e - 200) / 500f));
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(cx, cyMid + (float) Math.sin(et * 2f) * 3f);
            ctx.getMatrices().scale(sx * hp, hp);
            fillDisc(ctx, 0, 0, (int) (hsz * 0.82f), 0xE0201A, a, 3);
            fillDisc(ctx, 0, 0, (int) (hsz * 0.74f), 0xFFD21F, a, 3);
            drawHead(ctx, payer, -hsz / 2, -hsz / 2, hsz);
            if (cosY < 0f) ctx.fill(-hsz / 2, -hsz / 2, hsz / 2, hsz / 2, argb(80, 0, 0, 0));
            ctx.getMatrices().popMatrix();

            // the amount
            long es = e - 500;
            if (es >= 0) {
                Text amountText = Text.literal(amount).formatted(Formatting.BOLD);
                int tw = Math.max(1, tr.getWidth(amountText));
                float scale = Math.min(Math.min(14f, sw * 0.85f / tw), sh * 0.2f / 9f);
                float sp = clamp01(es / 350f);
                float f = 1f + (1f - easeOutBack(sp)) * 2.2f;
                float spinIn = (1f - easeOutCubic(clamp01(es / 900f))) * 6.2832f;
                float sway = 0.35f * (float) Math.sin(t * 1.5f) * clamp01((es - 900) / 600f);
                float ay = sh * 0.79f;
                drawGoldText(ctx, tr, amountText, tw, cx, ay, scale * f, spinIn + sway,
                        (int) (a * Math.min(1f, sp * 3f)), SHAZAM);
                float cp = clamp01((es - 300) / 300f);
                if (cp > 0f) {
                    int capY = (int) (ay + 9 * scale / 2f + 6);
                    ctx.drawCenteredTextWithShadow(tr, Text.literal("PAYMENT RECEIVED"), cx, capY,
                            argbRgb((int) (a * cp), SHAZAM.captionRgb()));
                    ctx.drawCenteredTextWithShadow(tr, Text.literal("from " + payer), cx, capY + 11,
                            argb((int) (a * cp), 0xDD, 0xDD, 0xDD));
                }
            }
            ctx.getMatrices().popMatrix();

            flash(ctx, sw, sh, elapsed, EX, 650, alpha, 0xFFFFFF, 1.0f);
            if (quality >= 1 && e > 1500) {
                rain(ctx, sw, sh, (e - 1500) / 1000f, alpha, quality == 1 ? 30 : 60, 2, true);
            }
        }
    }


    // ---------- tier 9 ($25B+): long thank-you letter, flash, signing, the poor duck, the End loot
    private static final long TY_TYPE_MS = 38, TY_LINE_PAUSE = 280, TY_PAGE_PAUSE = 1600, TY_START = 600, TY_HOLD = 2600;
    private static final long TY_SIGN = 7000, TY_HAND = 8000, TY_FIN = 13500;
    private static final int THANKS_PAGE = 7;
    private static final int F_TYPE = 1, F_SIGN = 2, F_STAMP = 4, F_HAND = 8, F_CATCH = 16, F_THANK = 32,
            F_FIN = 64, F_FIN2 = 128;
    private static final String[] HEART = {
            ".ff.ff.",
            "fwfffff",
            "fffffff",
            ".fffff.",
            "..fff..",
            "...f..."
    };

    private static String[] thanksLines() {
        return new String[]{
                "Dear " + payer + ",",
                "",
                "I honestly don't know where to start.",
                "You just sent me " + amount + ".",
                "That is an unbelievable amount of money.",
                "Nobody has ever been this generous to me.",
                "You could have spent it on anything,",
                "and you chose to make my day instead.",
                "I promise every cent goes to good use,",
                "mostly elytras and dragon eggs.",
                "Thank you for the support, for the laughs,",
                "and for believing in a broke little duck.",
                "You are the best, " + payer + ".",
                "THANK YOU SO MUCH!"
        };
    }

    /** Start time of each line; the last entry is when the typing finishes. */
    private static long[] thanksTimes(String[] lines) {
        long[] st = new long[lines.length + 1];
        long t = TY_START;
        for (int i = 0; i < lines.length; i++) {
            if (i == THANKS_PAGE) t += TY_PAGE_PAUSE;
            st[i] = t;
            t += lines[i].length() * TY_TYPE_MS + TY_LINE_PAUSE;
        }
        st[lines.length] = t;
        return st;
    }

    /** When the letter scene ends (typing finished + a moment to read it). */
    private static long thanksEnd() {
        long[] st = thanksTimes(thanksLines());
        return st[st.length - 1] + TY_HOLD;
    }

    private static void hearts(DrawContext ctx, int sw, int sh, float t, float alpha, int n, int px) {
        for (int i = 0; i < Math.min(n, MAX_P); i++) {
            float p = frac(t * (0.05f + 0.06f * rSpeed[i]) + rDelay[i]);
            float x = rx[i] * sw + (float) Math.sin(t * 1.3f + rPhase[i]) * 10f;
            float y = sh * (1.05f - p * 1.15f);
            float fa = (float) Math.sin(p * Math.PI);
            drawSprite(ctx, HEART, (int) x, (int) y, px, alpha * fa * 0.85f);
        }
    }

    private static void speechBubble(DrawContext ctx, TextRenderer tr, String say, int cx, int y, float scale, int a) {
        int bw = (int) (tr.getWidth(say) * scale) + 12;
        int bh = (int) (9 * scale) + 10;
        int bx = cx - bw / 2;
        ctx.fill(bx, y, bx + bw, y + bh, argb(a, 255, 255, 255));
        ctx.fill(cx - 2, y + bh, cx + 2, y + bh + 4, argb(a, 255, 255, 255));
        drawOutlined(ctx, tr, Text.literal(say), cx, y + bh / 2f, scale, 0x222222, 0xFFFFFF, a);
    }

    private static void arm(DrawContext ctx, float sx, float sy, int aw, int len, float ang, int a) {
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(sx, sy);
        ctx.getMatrices().rotate(ang);
        ctx.fill(-aw / 2, -aw / 2, aw / 2, len, argbRgb(a, 0x22A6C8));
        ctx.fill(-aw / 2, len - aw, aw / 2, len, argbRgb(a, 0xE0AC82));
        ctx.getMatrices().popMatrix();
    }

    /** The payer as a blocky figure with their own face. Arm angles: 0 = hanging down, -PI/2 = pointing right. */
    private static void person(DrawContext ctx, int cx, int yFeet, int hs, int a, float rightArm, float leftArm) {
        int legH = (int) (hs * 1.5f);
        int aw = Math.max(4, hs / 2);
        int torsoTop = yFeet - legH - legH;
        int headTop = torsoTop - hs;
        ctx.fill(cx - hs / 2, yFeet - legH, cx, yFeet, argbRgb(a, 0x2B2B9A));
        ctx.fill(cx, yFeet - legH, cx + hs / 2, yFeet, argbRgb(a, 0x24248A));
        ctx.fill(cx - hs / 2, yFeet - Math.max(2, hs / 6), cx, yFeet, argbRgb(a, 0x555555));
        ctx.fill(cx, yFeet - Math.max(2, hs / 6), cx + hs / 2, yFeet, argbRgb(a, 0x555555));
        ctx.fill(cx - hs / 2, torsoTop, cx + hs / 2, torsoTop + legH, argbRgb(a, 0x22A6C8));
        arm(ctx, cx - hs / 2 - aw / 2f, torsoTop + aw / 2f, aw, (int) (hs * 1.5f), leftArm, a);
        arm(ctx, cx + hs / 2 + aw / 2f, torsoTop + aw / 2f, aw, (int) (hs * 1.5f), rightArm, a);
        drawHead(ctx, payer, cx - hs / 2, headTop, hs);
    }

    private static void paperSheet(DrawContext ctx, int cx, int cy, int w, int h, int a, boolean signed) {
        ctx.fill(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, argbRgb(a, 0xBBB4A0));
        ctx.fill(cx - w / 2 + 1, cy - h / 2 + 1, cx + w / 2 - 1, cy + h / 2 - 1, argbRgb(a, 0xF4EFE0));
        for (int k = 0; k < 4; k++) {
            int ly = cy - h / 2 + 4 + k * Math.max(3, h / 7);
            ctx.fill(cx - w / 2 + 3, ly, cx + w / 2 - 3, ly + 1, argbRgb(a, 0xA8A298));
        }
        if (signed) {
            line(ctx, cx - w * 0.3f, cy + h * 0.32f, cx + w * 0.3f, cy + h * 0.28f, 2, argbRgb(a, 0x10206A), 1);
        }
    }

    private static void thankYouIntro(DrawContext ctx, TextRenderer tr, int sw, int sh, long elapsed, float alpha) {
        long s0 = thanksEnd();
        long h0 = s0 + TY_SIGN;
        long f0 = h0 + TY_HAND;
        if (elapsed < s0) {
            thanksScene(ctx, tr, sw, sh, elapsed, alpha, s0);
        } else if (elapsed < h0) {
            signScene(ctx, tr, sw, sh, elapsed - s0, alpha);
            flash(ctx, sw, sh, elapsed, s0, 900, alpha, 0xFFFFFF, 1.0f);
        } else if (elapsed < f0) {
            handScene(ctx, tr, sw, sh, elapsed - h0, alpha);
            flash(ctx, sw, sh, elapsed, h0, 400, alpha, 0xFFFFFF, 0.6f);
        } else {
            finaleScene(ctx, tr, sw, sh, elapsed - f0, alpha);
            flash(ctx, sw, sh, elapsed, f0, 900, alpha, 0xE8D8FF, 1.0f);
        }
    }

    // ---- scene 1: the letter
    private static void thanksScene(DrawContext ctx, TextRenderer tr, int sw, int sh, long elapsed,
                                    float alpha, long aEnd) {
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        float t = elapsed / 1000f;
        ctx.fill(0, 0, sw, sh, argbRgb((int) (a * 0.96f * clamp01(elapsed / 400f)), 0x0C0A1E));
        glow(ctx, cx, sh / 2, (int) (sw * 0.55f), (int) (sh * 0.5f), (int) (a * 0.22f), 1f, 0xFFB030, quality == 0 ? 1 : 3);
        if (quality >= 1) hearts(ctx, sw, sh, t, alpha, quality == 1 ? 10 : 20, Math.max(2, sh / 110));

        String[] lines = thanksLines();
        long[] st = thanksTimes(lines);
        int cur = 0;
        for (int i = 0; i < lines.length; i++) if (elapsed >= st[i]) cur = i;
        int page = cur >= THANKS_PAGE ? 1 : 0;
        int from = page == 0 ? 0 : THANKS_PAGE;
        int to = page == 0 ? THANKS_PAGE : lines.length;

        int maxW = 1;
        for (int i = from; i < to; i++) maxW = Math.max(maxW, tr.getWidth(Text.literal(lines[i])));
        float scale = Math.min(Math.min(2.6f * Math.max(1f, sh / 270f), sw * 0.9f / maxW), sh * 0.8f / ((to - from) * 13f));
        float lineH = 13f * scale;
        float top = sh / 2f - (to - from) * lineH / 2f + lineH / 2f;

        float pageA = 1f;
        if (page == 1) pageA = clamp01((elapsed - st[THANKS_PAGE]) / 300f);
        else if (elapsed > st[THANKS_PAGE] - 400) pageA = 1f - clamp01((elapsed - (st[THANKS_PAGE] - 400)) / 400f);
        int ta = (int) (a * pageA);

        for (int i = from; i < to; i++) {
            if (elapsed < st[i]) continue;
            String full = lines[i];
            int typed = (int) Math.min(full.length(), (elapsed - st[i]) / TY_TYPE_MS);
            if (typed <= 0) continue;
            boolean typing = typed < full.length();
            String cursor = (typing && (elapsed / 250) % 2 == 0) ? "_" : "";
            String shown = full.substring(0, typed) + cursor;
            int fullW = tr.getWidth(Text.literal(full));
            int w = tr.getWidth(Text.literal(shown));
            float left = cx - fullW * scale / 2f;
            int fill = (i == 0 || i == lines.length - 1) ? 0xFFD21F : 0xFFF1D0;
            drawOutlined(ctx, tr, Text.literal(shown), left + w * scale / 2f, top + (i - from) * lineH,
                    scale, fill, 0x1A0A00, ta);
            if (typing && i == cur && typed != lastTick) {
                lastTick = typed;
                if (typed % 2 == 0) play(SoundEvents.BLOCK_COMPARATOR_CLICK, 1.7f, 0.25f);
            }
        }

        // the whole screen whites out when the letter ends
        if (elapsed >= aEnd - 800) {
            float wp = clamp01((elapsed - (aEnd - 800)) / 800f);
            ctx.fill(0, 0, sw, sh, argb((int) (a * wp), 255, 255, 255));
            if ((tyFlags & F_TYPE) == 0) {
                tyFlags |= F_TYPE;
                play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.7f, 1.0f);
            }
        }
    }

    // ---- scene 2: the payer signs the paper; the price sits at the bottom
    private static void signScene(DrawContext ctx, TextRenderer tr, int sw, int sh, long e, float alpha) {
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        float et = e / 1000f;
        if ((tyFlags & F_SIGN) == 0) {
            tyFlags |= F_SIGN;
            play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.2f);
        }
        ctx.fill(0, 0, sw, sh, argbRgb(a, 0x232842));
        ctx.fill(0, 0, sw, (int) (sh * 0.06f), argbRgb(a, 0x1A1E34));
        int deskY = (int) (sh * 0.58f);
        int hs = (int) (sh * 0.17f);
        int aw = Math.max(4, hs / 2);
        int torsoH = (int) (hs * 1.5f);
        int off = (int) ((1f - easeOutCubic(clamp01(e / 900f))) * sh * 0.5f);
        int pcx = cx - (int) (sw * 0.17f);
        int torsoTop = deskY - torsoH + off;
        int headTop = torsoTop - hs + (int) (Math.sin(et * 3f) * 1.5f);

        // person behind the desk
        ctx.fill(pcx - hs / 2, torsoTop, pcx + hs / 2, deskY + off, argbRgb(a, 0x22A6C8));
        ctx.fill(pcx - hs / 2 - aw, torsoTop, pcx - hs / 2, deskY + off, argbRgb(a, 0x1C8CAA));
        ctx.fill(pcx + hs / 2, torsoTop, pcx + hs / 2 + aw, torsoTop + aw, argbRgb(a, 0x22A6C8));
        drawHead(ctx, payer, pcx - hs / 2, headTop, hs);

        // desk
        ctx.fill(0, deskY, sw, sh, argbRgb(a, 0x6B4A2A));
        ctx.fill(0, deskY, sw, deskY + 4, argbRgb(a, 0x8A6238));
        for (int x = 0; x < sw; x += Math.max(8, sw / 6)) {
            ctx.fill(x, deskY + 4, x + 1, sh, argbRgb((int) (a * 0.3f), 0x3A2410));
        }

        // the paper slides onto the desk
        int pw = (int) (sw * 0.34f);
        int ph = (int) (sh * 0.30f);
        float slide = 1f - easeOutCubic(clamp01(e / 900f));
        int paperCx = cx + (int) (sw * 0.09f) + (int) (slide * sw * 0.3f);
        int paperTop = deskY + 8;
        ctx.fill(paperCx - pw / 2 + 3, paperTop + 3, paperCx + pw / 2 + 3, paperTop + ph + 3, argb((int) (a * 0.35f), 0, 0, 0));
        ctx.fill(paperCx - pw / 2, paperTop, paperCx + pw / 2, paperTop + ph, argbRgb(a, 0xBBB4A0));
        ctx.fill(paperCx - pw / 2 + 1, paperTop + 1, paperCx + pw / 2 - 1, paperTop + ph - 1, argbRgb(a, 0xF4EFE0));
        ctx.drawCenteredTextWithShadow(tr, Text.literal("DEED OF GIFT"), paperCx, paperTop + 4, argb(a, 0x30, 0x2A, 0x20));
        for (int k = 0; k < 3; k++) {
            int ly = paperTop + 17 + k * 7;
            ctx.fill(paperCx - pw / 2 + 6, ly, paperCx + pw / 2 - 6, ly + 2, argbRgb((int) (a * 0.7f), 0xB8B2A6));
        }
        ctx.drawCenteredTextWithShadow(tr, Text.literal("AMOUNT: " + amount), paperCx, paperTop + 38, argb(a, 0x60, 0x20, 0x10));
        float sx0 = paperCx - pw * 0.30f;
        float sw0 = pw * 0.62f;
        float base = paperTop + ph - 12f;
        float amp = ph * 0.13f;
        ctx.fill((int) sx0 - 8, (int) base - 1, (int) (sx0 + sw0), (int) base, argbRgb((int) (a * 0.6f), 0x555555));
        ctx.drawCenteredTextWithShadow(tr, Text.literal("x"), (int) sx0 - 4, (int) base - 9, argb(a, 0x40, 0x40, 0x40));

        // the signature is drawn stroke by stroke, and the pen follows it
        float u = clamp01((e - 1300) / 3800f);
        int segs = 70;
        int upto = (int) (u * segs);
        float tipX = sx0, tipY = base;
        for (int k = 0; k < upto; k++) {
            float u0 = k / (float) segs, u1 = (k + 1) / (float) segs;
            float x0 = sx0 + u0 * sw0, x1 = sx0 + u1 * sw0;
            float y0 = base - amp * (0.9f * (float) Math.abs(Math.sin(u0 * 15.7f)) * (1f - 0.5f * u0) + 0.25f * (float) Math.sin(u0 * 31f));
            float y1 = base - amp * (0.9f * (float) Math.abs(Math.sin(u1 * 15.7f)) * (1f - 0.5f * u1) + 0.25f * (float) Math.sin(u1 * 31f));
            line(ctx, x0, y0, x1, y1, 2, argbRgb(a, 0x10206A), 1);
            tipX = x1;
            tipY = y1;
        }
        if (u >= 1f) line(ctx, sx0, base + 4, sx0 + sw0, base + 3, 1, argbRgb(a, 0x10206A), 1);
        if (e >= 1300 && u < 1f) {
            long now = System.currentTimeMillis();
            if (now - lastClickMs > 90) {
                lastClickMs = now;
                play(SoundEvents.BLOCK_COMPARATOR_CLICK, 1.9f, 0.3f);
            }
        }

        // arm reaching from the shoulder to the pen
        float shX = pcx + hs / 2f + aw / 2f;
        float shY = torsoTop + aw / 2f;
        float handX = tipX + 7, handY = tipY - 9;
        line(ctx, shX, shY, handX, handY, aw, argbRgb(a, 0x22A6C8), 1);
        ctx.fill((int) handX - aw / 2, (int) handY - aw / 2, (int) handX + aw / 2, (int) handY + aw / 2, argbRgb(a, 0xE0AC82));
        line(ctx, tipX, tipY, tipX + 7, tipY - 11, 2, argbRgb(a, 0x111111), 1);

        // SIGNED stamp
        if (e >= 5400) {
            float sp = clamp01((e - 5400) / 250f);
            float pop = 1f + 2f * (1f - easeOutCubic(sp));
            if ((tyFlags & F_STAMP) == 0) {
                tyFlags |= F_STAMP;
                play(SoundEvents.BLOCK_ANVIL_LAND, 1.4f, 0.6f);
            }
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(paperCx, paperTop + ph * 0.45f);
            ctx.getMatrices().rotate(-0.3f);
            drawOutlined(ctx, tr, Text.literal("SIGNED!").formatted(Formatting.BOLD), 0, 0, 2f * pop, 0xD01818, 0x500000,
                    (int) (a * Math.min(1f, sp * 3f)));
            ctx.getMatrices().popMatrix();
        }

        // the price at the bottom
        Text amountText = Text.literal(amount).formatted(Formatting.BOLD);
        int tw = Math.max(1, tr.getWidth(amountText));
        float scale = Math.min(Math.min(10f, sw * 0.5f / tw), sh * 0.12f / 9f);
        float sp = clamp01((e - 400) / 400f);
        float spinIn = (1f - easeOutCubic(clamp01((e - 400) / 900f))) * 6.2832f;
        if (e >= 400) {
            drawGoldText(ctx, tr, amountText, tw, cx, sh * 0.915f, scale * (1f + (1f - easeOutBack(sp)) * 2f),
                    spinIn + 0.2f * (float) Math.sin(et * 1.5f) * clamp01((e - 1300) / 600f), (int) (a * Math.min(1f, sp * 3f)), GOLD);
        }
    }

    // ---- scene 3: the payer hands the paper to the poor duck (you)
    private static void handScene(DrawContext ctx, TextRenderer tr, int sw, int sh, long e, float alpha) {
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        float et = e / 1000f;
        ctx.fill(0, 0, sw, sh, argbRgb(a, 0x232842));
        int floorTop = (int) (sh * 0.80f);
        ctx.fill(0, floorTop, sw, sh, argbRgb(a, 0x4A3A2A));
        ctx.fill(0, floorTop, sw, floorTop + 3, argbRgb(a, 0x6A5236));
        int feet = (int) (sh * 0.93f);

        int duckPx = Math.max(2, Math.round(sh * 0.40f / SPR_H));
        int duckH = SPR_H * duckPx;
        int duckW = SPR_W * duckPx;
        long ce = e - 3300;
        float jump = ce > 0 ? (float) Math.abs(Math.sin(ce / 1000f * 7f)) * 14f * (float) Math.exp(-ce / 900f) * Math.max(1f, sh / 270f) : 0f;
        int duckX = (int) (sw * 0.70f) - duckW / 2;
        int duckY = feet - duckH - (int) jump;
        drawSprite(ctx, RAGGED, duckX, duckY, duckPx, alpha);

        int hs = duckH / 4;
        int aw = Math.max(4, hs / 2);
        int pcx = (int) (sw * 0.28f);
        int armLen = (int) (hs * 1.5f);
        int torsoTop = feet - hs * 3;
        float shX = pcx + hs / 2f + aw / 2f;
        float shY = torsoTop + aw / 2f;

        float raise = easeOutCubic(clamp01((e - 300) / 900f));
        float rightAng = -1.5708f * raise;
        if (e >= 3300) {
            float wv = clamp01((e - 3300) / 500f);
            rightAng = -1.5708f + wv * (-2.6f + 1.5708f) + 0.25f * (float) Math.sin(et * 9f) * wv;
        }
        person(ctx, pcx, feet, hs, a, rightAng, 0.05f);
        ctx.drawCenteredTextWithShadow(tr, Text.literal(payer), pcx, torsoTop - hs - 12, argb(a, 255, 255, 255));

        // the paper: in the payer's hand, thrown across, then held by the duck
        float tipX = shX + armLen;
        float tipY = shY;
        float p1x = duckX + 6f * duckPx;
        float p1y = duckY + 24f * duckPx;
        int pw = Math.max(10, (int) (hs * 0.75f));
        int ph = (int) (pw * 1.3f);
        float px, py, rot = 0f;
        if (e < 300) {
            px = shX + armLen * (float) Math.sin(-rightAng);
            py = shY + armLen * (float) Math.cos(rightAng);
        } else if (e < 1500) {
            px = shX + armLen * (float) Math.sin(-rightAng);
            py = shY + armLen * (float) Math.cos(rightAng);
        } else if (e < 3300) {
            float u = clamp01((e - 1500) / 1800f);
            float k = u * u * (3f - 2f * u);
            px = tipX + (p1x - tipX) * k;
            py = tipY + (p1y - tipY) * k - (float) Math.sin(Math.PI * u) * sh * 0.14f;
            rot = u * 6.2832f * 1.5f;
        } else {
            px = p1x;
            py = p1y - jump * 0.6f;
        }
        if ((tyFlags & F_HAND) == 0 && e >= 1500) {
            tyFlags |= F_HAND;
            play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.2f, 1.0f);
        }
        if ((tyFlags & F_CATCH) == 0 && e >= 3300) {
            tyFlags |= F_CATCH;
            play(SoundEvents.ENTITY_VILLAGER_CELEBRATE, 1.0f, 1.0f);
        }
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(px, py);
        ctx.getMatrices().rotate(rot);
        paperSheet(ctx, 0, 0, pw, ph, a, true);
        ctx.getMatrices().popMatrix();

        // reactions
        float bs = Math.max(1f, sh / 270f) * 1.2f;
        if (e >= 3300 && e < 5200) {
            speechBubble(ctx, tr, "WHAT?!", duckX + duckW / 2, duckY - (int) (22 * bs), bs, a);
        } else if (e >= 5200) {
            if ((tyFlags & F_THANK) == 0) {
                tyFlags |= F_THANK;
                play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
            }
            speechBubble(ctx, tr, "THANK YOU!!!", duckX + duckW / 2, duckY - (int) (22 * bs), bs * 1.2f, a);
            hearts(ctx, duckX + duckW + 20, duckY + duckH, et, alpha, 14, Math.max(2, sh / 110));
        }
        if (e >= 5600) {
            speechBubble(ctx, tr, "ENJOY!", pcx, torsoTop - hs - (int) (34 * bs), bs, a);
        }
    }

    // ---- scene 4: elytras, dragon heads and a dragon egg
    private static void finaleScene(DrawContext ctx, TextRenderer tr, int sw, int sh, long e, float alpha) {
        int a = (int) (alpha * 255);
        int cx = sw / 2;
        float et = e / 1000f;
        int nStars = quality == 0 ? 60 : quality == 1 ? 110 : 170;
        if ((tyFlags & F_FIN) == 0) {
            tyFlags |= F_FIN;
            play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 1.0f);
            play(SoundEvents.BLOCK_BELL_USE, 0.7f, 1.0f);
        }
        if ((tyFlags & F_FIN2) == 0 && e >= 2500) {
            tyFlags |= F_FIN2;
            play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
        }
        ctx.fill(0, 0, sw, sh, argbRgb(a, 0x0A0614));
        starfield(ctx, sw, sh, nStars, a, et, 0, 0, -1, 0f);
        float pulse = 0.7f + 0.3f * (float) Math.sin(et * 2.2f);
        int eggY = (int) (sh * 0.47f);
        glow(ctx, cx, eggY, (int) (sw * 0.5f), (int) (sh * 0.5f), (int) (a * 0.35f * pulse), 1f, 0x7A2BFF, quality == 0 ? 1 : 3);

        // big flapping elytra wings behind everything
        int wpx = Math.max(3, sw / 50);
        float flap = 0.18f + 0.30f * (float) Math.sin(et * 3.4f);
        float wIn = easeOutCubic(clamp01(e / 700f));
        float wa = alpha * 0.45f * wIn;
        float wy = sh * 0.46f;
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(cx - 8, wy);
        ctx.getMatrices().rotate(flap);
        drawSprite(ctx, ELYTRA_L, -20 * wpx, -2 * wpx, wpx, wa);
        ctx.getMatrices().popMatrix();
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(cx + 8, wy);
        ctx.getMatrices().rotate(-flap);
        drawSprite(ctx, ELYTRA_R, 0, -2 * wpx, wpx, wa);
        ctx.getMatrices().popMatrix();

        // items raining down
        if (quality >= 1) {
            int n = quality == 1 ? 10 : 20;
            for (int i = 0; i < n; i++) {
                float local = et - rDelay[i] * 0.6f;
                if (local < 0) continue;
                float y = ((local * rSpeed[i] * 0.4f) % 1.2f) - 0.1f;
                float x = rx[i] * sw + (float) Math.sin(local * 2f + rPhase[i]) * 14f;
                Item it = (i % 2 == 0) ? Items.ELYTRA : Items.DRAGON_HEAD;
                drawItemScaled(ctx, new ItemStack(it), x, y * sh, 1.0f + rSize[i] * 0.16f);
            }
        }

        // the dragon egg in the middle, a dragon head on each side
        float in = easeOutBack(clamp01((e - 300) / 800f));
        float eggScale = sh * 0.36f / 16f * in * (1f + 0.04f * (float) Math.sin(et * 3f));
        drawItemScaled(ctx, new ItemStack(Items.DRAGON_EGG), cx, eggY + (float) Math.sin(et * 1.6f) * 4f, eggScale);
        float headScale = sh * 0.22f / 16f * in;
        float headX = sw * 0.27f;
        drawItemScaled(ctx, new ItemStack(Items.DRAGON_HEAD), cx - headX, eggY + (float) Math.sin(et * 1.9f) * 5f, headScale);
        drawItemScaled(ctx, new ItemStack(Items.DRAGON_HEAD), cx + headX, eggY + (float) Math.sin(et * 1.9f + 1.5f) * 5f, headScale);
        if (quality >= 1) {
            int dots = quality == 1 ? 10 : 18;
            for (int i = 0; i < dots; i++) {
                float ang = et * 1.3f + i * 6.2832f / dots;
                int x = (int) (cx + Math.cos(ang) * sh * 0.27f);
                int y = (int) (eggY + Math.sin(ang) * sh * 0.09f * 2.2f);
                ctx.fill(x, y, x + 3, y + 3, argbRgb((int) (a * 0.8f), i % 2 == 0 ? 0xE0B0FF : 0xFFFFFF));
            }
        }

        // title, and what you got
        Text title = Text.literal("THANK YOU, " + payer.toUpperCase() + "!").formatted(Formatting.BOLD);
        int ttw = Math.max(1, tr.getWidth(title));
        float tScale = Math.min(Math.min(8f, sw * 0.88f / ttw), sh * 0.10f / 9f);
        float tsp = clamp01((e - 500) / 400f);
        float tSpin = (1f - easeOutCubic(clamp01((e - 500) / 900f))) * 6.2832f;
        if (e >= 500) {
            drawGoldText(ctx, tr, title, ttw, cx, sh * 0.09f, tScale * (1f + (1f - easeOutBack(tsp)) * 2f),
                    tSpin + 0.1f * (float) Math.sin(et * 1.4f), (int) (a * Math.min(1f, tsp * 3f)), ELYTRA);
        }
        if (e >= 1500) {
            Text sub = Text.literal("ELYTRAS + DRAGON HEADS + DRAGON EGG").formatted(Formatting.BOLD);
            float sScale = Math.min(2.2f * Math.max(1f, sh / 270f), sw * 0.9f / Math.max(1, tr.getWidth(sub)));
            float sa = clamp01((e - 1500) / 500f);
            drawOutlined(ctx, tr, sub, cx, sh * 0.745f, sScale, 0xE0D8FF, 0x1C1438, (int) (a * sa));
        }

        // the duck is rich now, and the payer waves
        int dpx = Math.max(2, Math.round(sh * 0.30f / SPR_H));
        int dH = SPR_H * dpx;
        int dW = SPR_W * dpx;
        float hop = (float) Math.abs(Math.sin(et * 3.2f)) * 10f * Math.max(1f, sh / 270f);
        drawSprite(ctx, RICH, (int) (sw * 0.10f) - dW / 2, sh - dH - 6 - (int) hop, dpx, alpha);
        float wave = -2.6f + 0.28f * (float) Math.sin(et * 8f);
        person(ctx, (int) (sw * 0.90f), sh - 6, dH / 4, a, wave, 0.05f);

        if (quality >= 1) {
            rain(ctx, sw, sh, et, alpha, quality == 1 ? 25 : 50, 2, true);
        }
    }

    // ------------------------------------------------------ tier 4: the big one
    private static void ragsToRiches(DrawContext ctx, TextRenderer tr, int sw, int sh, long elapsed, float alpha) {
        final long RAIN_START = 1500;
        final long FLIP = 2600;
        float t = elapsed / 1000f;
        boolean rich = elapsed >= FLIP;

        // dim "night" backdrop while he's poor, lighter once he's rich
        float dim = rich ? 0.12f : 0.45f;
        ctx.fill(0, 0, sw, sh, argb((int) (alpha * 255 * dim), 0, 0, 12));

        // rain of bills ramps up after RAIN_START
        if (elapsed >= RAIN_START) {
            float ramp = Math.min(1f, (elapsed - RAIN_START) / 1200f);
            rain(ctx, sw, sh, t - RAIN_START / 1000f, alpha, (int) ((quality == 0 ? 30 : quality == 1 ? 50 : 90) * ramp), 1, true);
        }

        // transformation flash + sound
        if (rich && !flipSoundPlayed) {
            flipSoundPlayed = true;
            play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            play(SoundEvents.ENTITY_VILLAGER_CELEBRATE, 1.0f, 1.0f);
        }
        flash(ctx, sw, sh, elapsed, FLIP, 450, alpha, 0xFFFFFF, 0.9f);

        // the duck
        int px = Math.max(2, Math.round(sh * 0.5f / SPR_H));
        int spriteH = SPR_H * px;
        int spriteW = SPR_W * px;
        int manX = sw / 2 - spriteW / 2 + 30;
        float bob = rich ? -Math.abs((float) Math.sin(t * 6f)) * 14f : (float) Math.sin(t * 2f) * 1.5f;
        // once rich he hops off the bottom of the screen to make room for the big card
        float exit = rich ? clamp01((elapsed - FLIP - 900) / 700f) : 0f;
        int manY = (int) (sh - spriteH - 14 + bob + exit * (spriteH + 40));
        float ma = alpha;
        if (manY < sh) {
            drawSprite(ctx, rich ? RICH : RAGGED, manX, manY, px, ma);
        }

        // cardboard sign, held in his left hand
        int sgW = 64, sgH = 38;
        int sgX = manX + 2 * px - sgW - 2;
        int sgY = manY + 16 * px;
        int a = (int) (ma * 255);
        if (manY < sh) {
            ctx.fill(sgX + sgW / 2 - 2, sgY + sgH, sgX + sgW / 2 + 2, manY + spriteH, argb(a, 0x6B, 0x4A, 0x2A));
            int board = rich ? argb(a, 0xFF, 0xC8, 0x2E) : argb(a, 0xB0, 0x8A, 0x5A);
            ctx.fill(sgX, sgY, sgX + sgW, sgY + sgH, board);
            ctx.fill(sgX, sgY, sgX + sgW, sgY + 1, argb(a, 0x3A, 0x2A, 0x1A));
            ctx.fill(sgX, sgY + sgH - 1, sgX + sgW, sgY + sgH, argb(a, 0x3A, 0x2A, 0x1A));
            ctx.fill(sgX, sgY, sgX + 1, sgY + sgH, argb(a, 0x3A, 0x2A, 0x1A));
            ctx.fill(sgX + sgW - 1, sgY, sgX + sgW, sgY + sgH, argb(a, 0x3A, 0x2A, 0x1A));
            String l1, l2;
            if (rich) { l1 = "THANKS"; l2 = "BOSS!"; }
            else if (elapsed >= RAIN_START) { l1 = "WAIT..."; l2 = "WHAT?!"; }
            else { l1 = "SPARE"; l2 = "CHANGE?"; }
            int ink = argb(a, 0x22, 0x18, 0x10);
            ctx.drawCenteredTextWithShadow(tr, Text.literal(l1), sgX + sgW / 2, sgY + 8, ink);
            ctx.drawCenteredTextWithShadow(tr, Text.literal(l2), sgX + sgW / 2, sgY + 21, ink);
        }

        // speech bubble once he's rich
        if (elapsed >= FLIP + 400 && exit <= 0f) {
            String say = "I'M RICH!!!";
            int bw = tr.getWidth(say) + 12;
            int bxp = manX + spriteW / 2 - bw / 2;
            int byp = manY - 26;
            ctx.fill(bxp, byp, bxp + bw, byp + 18, argb(a, 255, 255, 255));
            ctx.fill(manX + spriteW / 2 - 2, byp + 18, manX + spriteW / 2 + 2, byp + 22, argb(a, 255, 255, 255));
            ctx.drawCenteredTextWithShadow(tr, Text.literal(say), bxp + bw / 2, byp + 5, argb(a, 0x22, 0x22, 0x22));
        }

        // giant gold amount card after the flip
        if (elapsed >= FLIP) {
            titleCard(ctx, tr, sw, sh, elapsed - FLIP, alpha, 3, false, DIAMOND);
        }
    }

    // --------------------------------------------------------------- helpers
    /** Falling objects. kind 0 = coins, 1 = dollar bills, 2 = confetti. */
    private static void rain(DrawContext ctx, int sw, int sh, float t, float alpha,
                             int count, int kind, boolean loop) {
        count = Math.min(count, MAX_P);
        for (int i = 0; i < count; i++) {
            float local = t - rDelay[i];
            if (local < 0) continue;
            float y = loop ? ((local * rSpeed[i]) % 1.15f) - 0.08f : -0.05f + local * rSpeed[i];
            if (y > 1.05f) continue;
            int x = (int) (rx[i] * sw + Math.sin(local * 3 + rPhase[i]) * (kind == 0 ? 6 : 14));
            int yy = (int) (y * sh);
            int s = rSize[i];
            int a = (int) (alpha * 255);
            switch (kind) {
                case 0 -> {
                    ctx.fill(x, yy, x + s, yy + s, argb(a, 0xFF, 0xC8, 0x2E));
                    ctx.fill(x, yy, x + s - 1, yy + s - 1, argb(a, 0xFF, 0xE9, 0x7A));
                }
                case 1 -> {
                    int w = 10, h = 5;
                    ctx.fill(x, yy, x + w, yy + h, argb(a, 0x2E, 0x8B, 0x3A));
                    ctx.fill(x + 1, yy + 1, x + w - 1, yy + h - 1, argb(a, 0x6B, 0xD0, 0x7A));
                }
                default -> ctx.fill(x, yy, x + s, yy + s, argb(a, (rCol[i] >> 16) & 255, (rCol[i] >> 8) & 255, rCol[i] & 255));
            }
        }
    }

    private static void flash(DrawContext ctx, int sw, int sh, long elapsed, long at, long dur,
                              float alpha, int rgb, float strength) {
        long e = elapsed - at;
        if (e < 0 || e > dur) return;
        float f = 1f - e / (float) dur;
        ctx.fill(0, 0, sw, sh, argb((int) (alpha * f * strength * 255),
                (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255));
    }

    private static void drawSprite(DrawContext ctx, String[] rows, int x, int y, int px, float alpha) {
        int a = (int) (alpha * 255);
        int h = rows.length;
        boolean[][] used = new boolean[h][];
        for (int r = 0; r < h; r++) used[r] = new boolean[rows[r].length()];
        for (int r = 0; r < h; r++) {
            String row = rows[r];
            for (int c = 0; c < row.length(); c++) {
                if (used[r][c]) continue;
                char ch = row.charAt(c);
                int col = paletteColor(ch);
                if (col < 0) { used[r][c] = true; continue; }
                int w = 1;
                while (c + w < row.length() && !used[r][c + w] && row.charAt(c + w) == ch) w++;
                int hh = 1;
                outer:
                while (r + hh < h) {
                    String nr = rows[r + hh];
                    if (nr.length() < c + w) break;
                    for (int k = 0; k < w; k++) {
                        if (used[r + hh][c + k] || nr.charAt(c + k) != ch) break outer;
                    }
                    hh++;
                }
                for (int rr = 0; rr < hh; rr++)
                    for (int k = 0; k < w; k++) used[r + rr][c + k] = true;
                ctx.fill(x + c * px, y + r * px, x + (c + w) * px, y + (r + hh) * px,
                        argb(a, (col >> 16) & 255, (col >> 8) & 255, col & 255));
            }
        }
    }

    private static int paletteColor(char ch) {
        return switch (ch) {
            case 'b' -> 0x5A4A3A;
            case 's' -> 0xE0AC82;
            case 'd' -> 0x4A3A2A;
            case 'c' -> 0x6B6B55;
            case 'r' -> 0x9A4A3A;
            case 'p' -> 0x44485A;
            case 'o' -> 0x2A2A2A;
            case 'k' -> 0x111111;
            case 'h' -> 0x111111;
            case 'y' -> 0x000000;
            case 'w' -> 0xFFFFFF;
            case 't' -> 0xCC2222;
            case 'g' -> 0xFFC82E;
            case 'C', 'P' -> 0x1A1A2A;
            case 'n' -> 0x7A6650;
            case 'N' -> 0x3E3226;
            case 'e' -> 0x81816A;
            case 'E' -> 0x4F4F3F;
            case 'q' -> 0x3F6F8A;
            case 'u' -> 0x585C72;
            case 'U' -> 0x30334A;
            case 'l' -> 0x555555;
            case 'f' -> 0xB03030;
            case 'F' -> 0x7A1E1E;
            case 'v' -> 0x2C2C44;
            case 'V' -> 0x0E0E1A;
            case 'G' -> 0xB88A10;
            case 'S' -> 0xFFF0A0;
            case 'T' -> 0x8A1414;
            case 'z' -> 0x7A7A9A;
            case 'm' -> 0x9C98BA;
            case 'M' -> 0x6A6588;
            case 'L' -> 0xD6D2EE;
            case 'j' -> 0x37335A;
            case 'Y' -> 0xFFD23A;
            case 'a' -> 0xFFEB7A;
            case 'A' -> 0xD9A81E;
            case 'B' -> 0xFF8A1F;
            case 'X' -> 0xC9600F;
            default -> -1; // '.' = transparent
        };
    }

    /** Small top-center card (used for the tiny tier). {@code e} is ms since the card started. */
    private static void card(DrawContext ctx, TextRenderer tr, int sw, long e, float alpha,
                             String title, int accentRgb, int amountRgb, int cardW, int cardH) {
        if (e < 0) return;
        float slide = Math.min(1f, e / 450f);
        float ease = 1f - (float) Math.pow(1f - slide, 3);
        int cardX = (sw - cardW) / 2;
        int restY = 24;
        int cardY = (int) (-cardH + (restY + cardH) * ease);
        int a = (int) (alpha * 255);

        int ar = (accentRgb >> 16) & 255, ag = (accentRgb >> 8) & 255, ab = accentRgb & 255;
        ctx.fill(cardX + 2, cardY + 2, cardX + cardW + 2, cardY + cardH + 2, argb((int) (a * 0.35f), 0, 0, 0));
        ctx.fill(cardX, cardY, cardX + cardW, cardY + cardH, argb((int) (a * 0.92f), 0x16, 0x14, 0x1C));
        int border = argb(a, ar, ag, ab);
        ctx.fill(cardX, cardY, cardX + cardW, cardY + 1, border);
        ctx.fill(cardX, cardY + cardH - 1, cardX + cardW, cardY + cardH, border);
        ctx.fill(cardX, cardY, cardX + 1, cardY + cardH, border);
        ctx.fill(cardX + cardW - 1, cardY, cardX + cardW, cardY + cardH, border);

        int cx = cardX + cardW / 2;
        ctx.drawCenteredTextWithShadow(tr, Text.literal(title), cx, cardY + 7, argb(a, ar, ag, ab));

        float pop = Math.min(1f, Math.max(0f, (e - 250) / 350f));
        float scale = 1f + 0.5f * (float) Math.sin(pop * Math.PI) + 0.5f * pop;
        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().translate(cx, cardY + 22);
        ctx.getMatrices().scale(scale, scale);
        ctx.drawCenteredTextWithShadow(tr, Text.literal(amount), 0, 0,
                argb(a, (amountRgb >> 16) & 255, (amountRgb >> 8) & 255, amountRgb & 255));
        ctx.getMatrices().popMatrix();

        ctx.drawCenteredTextWithShadow(tr, Text.literal("from " + payer), cx, cardY + cardH - 14,
                argb(a, 0xDD, 0xDD, 0xDD));
    }

    // ------------------------------------------------------------- math/color
    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float easeOutCubic(float x) {
        float p = 1f - x;
        return 1f - p * p * p;
    }

    private static int lerpRgb(int c1, int c2, float k) {
        int r = (int) (((c1 >> 16) & 255) + (((c2 >> 16) & 255) - ((c1 >> 16) & 255)) * k);
        int g = (int) (((c1 >> 8) & 255) + (((c2 >> 8) & 255) - ((c1 >> 8) & 255)) * k);
        int b = (int) ((c1 & 255) + ((c2 & 255) - (c1 & 255)) * k);
        return (r << 16) | (g << 8) | b;
    }

    private static float easeOutBack(float x) {
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float p = x - 1f;
        return 1f + c3 * p * p * p + c1 * p * p;
    }

    private static float easeOutBounce(float x) {
        float n1 = 7.5625f, d1 = 2.75f;
        if (x < 1f / d1) return n1 * x * x;
        if (x < 2f / d1) { x -= 1.5f / d1; return n1 * x * x + 0.75f; }
        if (x < 2.5f / d1) { x -= 2.25f / d1; return n1 * x * x + 0.9375f; }
        x -= 2.625f / d1;
        return n1 * x * x + 0.984375f;
    }

    private static int argbRgb(int a, int rgb) {
        return argb(a, (rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255);
    }

    private static int argb(int a, int r, int g, int b) {
        a = Math.max(0, Math.min(255, a));
        r = Math.max(0, Math.min(255, r));
        g = Math.max(0, Math.min(255, g));
        b = Math.max(0, Math.min(255, b));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
