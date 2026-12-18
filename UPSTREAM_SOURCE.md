# Rufus source snapshot used by AndFus

The archive supplied for this project is Rufus 4.16. Its ZIP comment contains the Git commit:

`bed2c33669048a432c7135441d8cbcae72fd315f`

GitHub identifies that commit as **Rufus 4.16 (Build 2445)**, authored by the upstream project maintainer on 2026-11-17:
https://github.com/pbatard/rufus/commit/bed2c33669048a432c7135441d8cbcae72fd315f

The complete upstream source tree (including the C sources, resources, bootloader assets, and build files) is available at that exact revision. To check it out locally alongside AndFus:

```sh
git clone https://github.com/pbatard/rufus.git upstream/rufus
git -C upstream/rufus checkout bed2c33669048a432c7135441d8cbcae72fd315f
```

The AndFus Android application is a separate implementation. Do not attempt to compile Rufus' Windows Visual Studio/MinGW project as an Android app. Reuse of source modules must be selective: confirm portability, adapt Win32 dependencies, and preserve each module's license and attribution.
