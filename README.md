# DonutPay (Fabric 1.21.11)

A client-side Fabric mod containing the supplied `PayAnimation.java`.
It registers the animation as a HUD element and provides a local preview command.

## Preview in game

Install Fabric Loader for Minecraft 1.21.11 and Fabric API 0.141.7+1.21.11.
Build the mod, put the resulting `build/libs/donutpay-1.0.0.jar` in your
Minecraft `mods` folder, then run:

```text
/payanim <playerName> <amount>
```

Examples:

```text
/payanim Steve 250
/payanim Alex 2.5M
/payanim Notch 1B
```

This command only previews the animation locally. It does not send a payment,
detect server payments, or modify server data. A server-specific integration
or supported payment-mod hook is needed to trigger it automatically.

## Build

Requirements: Java 21 and Gradle 9.2.1.

```bash
gradle build
```

The remapped distributable jar is written to `build/libs/`.

## Publish to Modrinth from GitHub

1. Create a Modrinth project and copy its project ID or slug.
2. Replace `modrinth_project_id=CHANGE_ME` in `gradle.properties`.
3. Add a GitHub Actions repository secret named `MODRINTH_TOKEN`.
   The token needs the `CREATE_VERSION` scope. Never commit the token.
4. Push a version tag to GitHub:

   ```bash
   git tag v1.0.0
   git push origin v1.0.0
   ```

GitHub Actions builds the mod and publishes the remapped jar to Modrinth.

## Notes

- This project targets Minecraft 1.21.11 and Fabric only.
- The supplied source uses Yarn names, so the build uses Yarn mappings
  `1.21.11+build.3`. Fabric's 1.21.11 release notes recommend planning a
  move to Mojang mappings for later Minecraft versions.
- This is a starter integration. Verify the build in GitHub Actions before
  creating a public release.
