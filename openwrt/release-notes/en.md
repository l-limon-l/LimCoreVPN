A lite core for routers with little flash. «LimCore → System tools → Core and updates» now offers «Full / Lite» for the core. Lite is the same core and version without NaïveProxy, ACME and features LimCore does not use (Tailscale, OpenVPN and the like): half the space, downloaded from limcore.org rather than GitHub. To switch, choose «Lite» and press «Switch»; going back to the full one works the same way. The choice is there when a lite build exists for the router's processor (ARM, MIPS, x86, RISC-V).

A new look for the installer: steps with a progress bar, a spinner with seconds on long operations and a summary at the end. The installer asks which core to install and suggests the lite one when the full one does not fit in flash. Without questions: `--core=lite` or `--core=full`.

Fixed: a NaïveProxy node in the settings kept LimCore from starting, as the core is built without that protocol. Such a node now just does not work, the others do.
