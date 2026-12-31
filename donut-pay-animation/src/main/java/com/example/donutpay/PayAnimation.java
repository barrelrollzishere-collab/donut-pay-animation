package com.example.donutpay;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

import java.util.Random;

/**
 * Amount-based "you got paid" animations.
 *
 *  tier 0  under $1K          pocket change   - a few coins
 *  tier 1  $1K  - $999K       coin rain
 *  tier 2  $1M  - $99M        dollar-bill rain + confetti
 *  tier 3  $100M - $999M      fireworks + gold flash + bills
 *  tier 4  $1B and up         RAGS TO RICHES - a scruffy guy with a "SPARE CHANGE?" sign
 *                             gets showered in cash and turns into a boss
 */
public final class PayAnimation {

    // ------------------------------------------------------------------ state
    private static final int MAX_P = 160;
    private static final int BURSTS = 8;

    private static long startMs = -1;
    private static long totalMs = 4000;
    private static int tier = 1;
    private static String payer = "";
    private static String amount = "";
    private static boolean flipSoundPlayed = false;

    // falling particles (coins / bills / confetti)
    private static final float[] rx = new float[MAX_P];
    private static final float[] rDelay = new float[MAX_P];
    private static final float[] rSpeed = new float[MAX_P];
    private static final float[] rPhase = new float[MAX_P];
    private static final int[] rSize = new int[MAX_P];
    private static final int[] rCol = new int[MAX_P];

    // firework bursts
    private static final float[] bx = new float[BURSTS];
    private static final float[] by = new float[BURSTS];
    private static final float[] bt = new float[BURSTS];
    private static final int[] bCol = new int[BURSTS];

    private static final int[] CONFETTI = {0xFF5555, 0x55FF55, 0x5599FF, 0xFFFF55, 0xFF55FF, 0x55FFFF, 0xFFAA00};

    // ------------------------------------------------------------ pixel sprites
    // legend: b beanie  s skin  d beard  c ragged coat  r patch  p ragged pants  o shoes
    //         h hair  y shades  w shirt  t tie  g gold  C suit  P suit pants
    private static final String[] RAGGED = {
            "................",
            "....bbbbbbbb....",
            "...bbbbbbbbbb...",
            "...ssssssssss...",
            "...sskssssksss..",
            "...ssssssssss...",
            "...dddssssddd...",
            "....dddddddd....",
            "..cccccccccccc..",
            ".sccccrccccccs..",
            ".scccccccccccs..",
            "..cccccccrcccc..",
            "..cccccccccccc..",
            "...pppppppppp...",
            "...pppp..pppp...",
            "...pppp..pppp...",
            "...pppp..pppp...",
            "...pppp..pppp...",
            "...pppp..pppp...",
            "..oooo....oooo..",
            "..oooo....oooo.."
    };
    private static final String[] RICH = {
            "................",
            "....hhhhhhhh....",
            "...hhhhhhhhhh...",
            "...ssssssssss...",
            "...yyyyyyyyyy...",
            "...ssssssssss...",
            "....ssssssss....",
            "......ssss......",
            "..CCCwwttwCCCC..",
            ".sCCgwwttwwgCCs.",
            ".sCCgggggggCCCs.",
            "..CCCCCtCCCCCC..",
            "..CCCCCCCCCCCC..",
            "...PPPPPPPPPP...",
            "...PPPP..PPPP...",
            "...PPPP..PPPP...",
            "...PPPP..PPPP...",
            "...PPPP..PPPP...",
            "...PPPP..PPPP...",
            "..gggg....gggg..",
            "..gggg....gggg.."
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

    private static int tierOf(double v) {
        if (v < 1e3) return 0;
        if (v < 1e6) return 1;
        if (v < 1e8) return 2;
        if (v < 1e9) return 3;
        return 4;
    }

    // ------------------------------------------------------------------- start
    public static void start(String name, String amt) {
        payer = name;
        amount = amt.startsWith("$") ? amt : "$" + amt;
        tier = tierOf(parseAmount(amt));
        totalMs = switch (tier) {
            case 0 -> 3000;
            case 1 -> 4000;
            case 2 -> 5000;
            case 3 -> 6000;
            default -> 8000;
        };
        startMs = System.currentTimeMillis();
        flipSoundPlayed = false;

        Random r = new Random();
        for (int i = 0; i < MAX_P; i++) {
            rx[i] = r.nextFloat();
            rDelay[i] = r.nextFloat() * 1.6f;
            rSpeed[i] = 0.35f + r.nextFloat() * 0.45f;
            rPhase[i] = r.nextFloat() * 6.28f;
            rSize[i] = 3 + r.nextInt(4);
            rCol[i] = CONFETTI[r.nextInt(CONFETTI.length)];
        }
        for (int i = 0; i < BURSTS; i++) {
            bx[i] = 0.15f + r.nextFloat() * 0.7f;
            by[i] = 0.15f + r.nextFloat() * 0.35f;
            bt[i] = 0.3f + i * 0.55f + r.nextFloat() * 0.2f;
            bCol[i] = CONFETTI[r.nextInt(CONFETTI.length)];
        }

        switch (tier) {
            case 0 -> play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f);
            case 1 -> {
                play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.2f, 1.0f);
                play(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.0f);
            }
            case 2 -> {
                play(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
                play(SoundEvents.ENTITY_VILLAGER_CELEBRATE, 1.0f, 1.0f);
            }
            case 3 -> {
                play(SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH, 1.0f, 1.0f);
                play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            }
            default -> play(SoundEvents.ENTITY_VILLAGER_NO, 0.8f, 1.0f); // sad guy at the start
        }
    }

    private static void play(SoundEvent e, float pitch, float vol) {
        MinecraftClient.getInstance().getSoundManager().play(PositionedSoundInstance.master(e, pitch, vol));
    }

    // ------------------------------------------------------------------ render
    public static void render(DrawContext ctx, RenderTickCounter tick) {
        if (startMs < 0) return;
        long elapsed = System.currentTimeMillis() - startMs;
        if (elapsed > totalMs) {
            startMs = -1;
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
                rain(ctx, sw, sh, t, alpha, 14, 0, false, 1f);
                card(ctx, tr, sw, elapsed, alpha, "POCKET CHANGE", 0xC0C0C0, 0xAAAAAA, 150, 50);
            }
            case 1 -> {
                rain(ctx, sw, sh, t, alpha, 70, 0, false, 1f);
                card(ctx, tr, sw, elapsed, alpha, "PAYMENT RECEIVED", 0xFFC82E, 0x55FF7F, 190, 56);
            }
            case 2 -> {
                rain(ctx, sw, sh, t, alpha, 110, 1, true, 1f);
                rain(ctx, sw, sh, t, alpha, 50, 2, true, 1f);
                card(ctx, tr, sw, elapsed, alpha, "BIG PAYMENT!", 0x55FF55, 0xFFFFFF, 200, 58);
            }
            case 3 -> {
                flash(ctx, sw, sh, elapsed, 0, 500, alpha, 0xFFD24A, 0.5f);
                fireworks(ctx, sw, sh, t, alpha);
                rain(ctx, sw, sh, t, alpha, 90, 1, true, 1f);
                card(ctx, tr, sw, elapsed, alpha, "MEGA PAYMENT!!", 0xFFAA00, 0xFFFF55, 210, 62);
            }
            default -> ragsToRiches(ctx, tr, sw, sh, elapsed, alpha);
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
            rain(ctx, sw, sh, t - RAIN_START / 1000f, alpha, (int) (MAX_P * ramp), 1, true, ramp);
        }

        // transformation flash + sound
        if (rich && !flipSoundPlayed) {
            flipSoundPlayed = true;
            play(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            play(SoundEvents.ENTITY_VILLAGER_CELEBRATE, 1.0f, 1.0f);
        }
        flash(ctx, sw, sh, elapsed, FLIP, 450, alpha, 0xFFFFFF, 0.9f);

        // the man
        int px = 5;
        int spriteH = RAGGED.length * px;
        int spriteW = 16 * px;
        int manX = sw / 2 - spriteW / 2 + 30;
        float bob = rich ? -Math.abs((float) Math.sin(t * 6f)) * 14f : (float) Math.sin(t * 2f) * 1.5f;
        int manY = (int) (sh - spriteH - 14 + bob);
        drawSprite(ctx, rich ? RICH : RAGGED, manX, manY, px, alpha);

        // cardboard sign on a stick
        int sgW = 64, sgH = 38;
        int sgX = manX - sgW - 14;
        int sgY = manY + 40;
        int a = (int) (alpha * 255);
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

        // speech bubble once he's rich
        if (elapsed >= FLIP + 400) {
            String say = "I'M RICH!!!";
            int bw = tr.getWidth(say) + 12;
            int bxp = manX + spriteW / 2 - bw / 2;
            int byp = manY - 26;
            ctx.fill(bxp, byp, bxp + bw, byp + 18, argb(a, 255, 255, 255));
            ctx.fill(manX + spriteW / 2 - 2, byp + 18, manX + spriteW / 2 + 2, byp + 22, argb(a, 255, 255, 255));
            ctx.drawCenteredTextWithShadow(tr, Text.literal(say), bxp + bw / 2, byp + 5, argb(a, 0x22, 0x22, 0x22));
        }

        // amount card after the flip
        if (elapsed >= FLIP) {
            card(ctx, tr, sw, elapsed - FLIP, alpha, "BILLIONAIRE MOMENT", 0xFFC82E, 0x55FF7F, 220, 62);
        }
    }

    // --------------------------------------------------------------- helpers
    /** Falling objects. kind 0 = coins, 1 = dollar bills, 2 = confetti. */
    private static void rain(DrawContext ctx, int sw, int sh, float t, float alpha,
                             int count, int kind, boolean loop, float intensity) {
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
                    ctx.fill(x + 4, yy + 1, x + 6, yy + h - 1, argb(a, 0x2E, 0x8B, 0x3A));
                }
                default -> ctx.fill(x, yy, x + s, yy + s, argb(a, (rCol[i] >> 16) & 255, (rCol[i] >> 8) & 255, rCol[i] & 255));
            }
        }
    }

    private static void fireworks(DrawContext ctx, int sw, int sh, float t, float alpha) {
        for (int b = 0; b < BURSTS; b++) {
            float life = t - bt[b];
            if (life < 0 || life > 1.5f) continue;
            float fade = 1f - life / 1.5f;
            int cx = (int) (bx[b] * sw);
            int cy = (int) (by[b] * sh);
            for (int k = 0; k < 26; k++) {
                double ang = k / 26.0 * Math.PI * 2 + b * 0.3;
                float speed = 90 + (k % 3) * 25;
                int x = (int) (cx + Math.cos(ang) * speed * life);
                int y = (int) (cy + Math.sin(ang) * speed * life + 60 * life * life);
                int c = bCol[b];
                int a = (int) (alpha * fade * 255);
                ctx.fill(x, y, x + 3, y + 3, argb(a, (c >> 16) & 255, (c >> 8) & 255, c & 255));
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
        for (int r = 0; r < rows.length; r++) {
            String row = rows[r];
            for (int c = 0; c < row.length(); c++) {
                int col = paletteColor(row.charAt(c));
                if (col < 0) continue;
                ctx.fill(x + c * px, y + r * px, x + (c + 1) * px, y + (r + 1) * px,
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
            default -> -1; // '.' = transparent
        };
    }

    /** Top-center "payment received" card. {@code e} is ms since the card started. */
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

        float shineP = (e - 500) / 900f;
        if (shineP > 0 && shineP < 1) {
            int sx = cardX + (int) (shineP * (cardW + 30)) - 15;
            for (int row = 0; row < cardH - 2; row++) {
                int x0 = Math.max(sx + (cardH - row) / 3, cardX + 1);
                int x1 = Math.min(sx + (cardH - row) / 3 + 10, cardX + cardW - 1);
                if (x1 > x0) ctx.fill(x0, cardY + 1 + row, x1, cardY + 2 + row, argb((int) (a * 0.18f), 255, 255, 255));
            }
        }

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

    private static int argb(int a, int r, int g, int b) {
        a = Math.max(0, Math.min(255, a));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
