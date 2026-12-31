# Donut Pay Animation (Fabric, client-side)

Plays a slide-in "PAYMENT RECEIVED" card, falling gold coins and a sound whenever
a chat/action-bar line like `Steve paid you $2.5M` arrives. Visual only: it never
sends packets or touches your balance.

## Build
1. Install JDK 21.
2. Open `gradle.properties` and check the versions against https://fabricmc.net/develop
   (pick Minecraft 1.21.11, copy the Yarn / Loader / Fabric API values).
3. Run `gradle build` (or `gradle wrapper` first, then `./gradlew build`).
4. Jar is in `build/libs/donut-pay-animation-1.0.0.jar` (not the `-sources` one).
5. Drop it in `.minecraft/mods` with Fabric Loader + Fabric API for 1.21.11.

## Test without being paid
In-game run `/payanimtest` (default 2.5M) or `/payanimtest 500`, `/payanimtest 5M`, `/payanimtest 300M`, `/payanimtest 1B`.

| Amount | Animation |
|---|---|
| under $1K | pocket change (few coins) |
| $1K - $999K | gold title card + coin rain |
| $1M - $99M | bigger gold title card + dollar-bill rain, light screen shake |
| $100M - $999M | HUGE gold title card: payer's head, giant 3D gold amount slams in, gold shards, ripples, screen shake |
| $1B+ | rags to riches: scruffy guy with a SPARE CHANGE sign gets showered in cash, turns into a boss, then the huge gold amount card slams in |

## If it doesn't trigger on DonutSMP
The server's exact wording may differ. Edit the `PAID_YOU` regex in
`DonutPayAnimationClient.java`. Run `/payanimtest` to confirm the animation itself works.

## Tweaks
All timing/colors/sizes are constants at the top of `PayAnimation.java`.
