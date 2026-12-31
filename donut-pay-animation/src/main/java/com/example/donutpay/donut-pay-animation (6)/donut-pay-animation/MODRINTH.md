# Modrinth listing (copy/paste)

**Name:** Donut Pay Animation
**Summary (<=256 chars):** Plays a fun client-side animation whenever someone pays you on DonutSMP - bigger payments get bigger animations, up to a rags-to-riches scene at $1B.
**Project type:** Mod
**Loader:** Fabric
**Game version:** 1.21.11
**Environments:** Client = required, Server = unsupported
**Categories:** Decoration, Utility (or Social)
**License:** MIT
**Dependency:** Fabric API (required)
**Icon:** modrinth-icon.png

## Description (paste into the body)

Get paid on DonutSMP and watch your screen react.

The mod reads incoming chat/action-bar lines like `Steve paid you $2.5M` and plays an animation based on the amount:

- **Under $1K** - pocket change (a few coins)
- **$1K - $999K** - gold title card with the payer's head and coin rain
- **$1M - $99M** - bigger gold title card, dollar-bill rain, screen shake
- **$100M - $999M** - huge 3D gold amount that slams in with the payer's head, gold shards, ripples and screen shake
- **$1B+** - rags to riches: a scruffy guy with a "SPARE CHANGE?" sign gets showered in cash and turns into a boss

**Visual only.** Client-side, never sends packets, never touches payments or your balance.

**Preview it anywhere:** `/payanimtest`, `/payanimtest 500`, `/payanimtest 5M`, `/payanimtest 1B`

Not affiliated with DonutSMP, Mojang or Microsoft.

## Version entry
**Version number:** 1.0.0
**Version title:** 1.0.0
**Release channel:** Release (or Beta for first upload)
**Changelog:** Initial release: 5 amount-based payment animations.
**File:** build/libs/donut-pay-animation-1.0.0.jar  (NOT the -sources jar)
