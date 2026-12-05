package dev.hfw.data

/**
 * Turns what the hook reported into the state the UI shows. Pure, so it is unit-tested on the JVM.
 *
 * The boot-time probe is the only source of truth: ledger entries from earlier boots say nothing about whether a *new* overlay
 * can be created now, so they are not consulted. A real overlay attempt updates the probe result inside the hook.
 */
object IconHealthResolver {
    /**
     * A module (first install or update) was installed during this boot and is newer than the one that ran at boot, so its
     * files only take effect after a reboot. [pendingVersion] comes from the install marker, which carries the current boot id and
     * so disappears by itself after the reboot; [activeVersion] is 0 when no module marker was written at boot (an old module).
     */
    fun moduleRebootPending(pendingVersion: Int, activeVersion: Int): Boolean = pendingVersion > 0 && pendingVersion > activeVersion

    /**
     * @param installedThisBoot the module was installed during this boot (its install marker carries the current boot id),
     * so its rule is not loaded until the next reboot.
     */
    fun resolve(supported: Boolean, online: Boolean, probe: IconProbeInfo?, installedThisBoot: Boolean): IconHealth = when {
        !supported -> IconHealth.UNSUPPORTED
        !online || probe == null || probe.state == "unknown" -> IconHealth.UNKNOWN
        probe.state == "ok" -> IconHealth.WORKING
        probe.cause == "selinux" -> when {
            probe.markerPresent -> IconHealth.INSTALLED_INEFFECTIVE // the module ran this boot, yet the rule is not effective
            installedThisBoot -> IconHealth.REBOOT_NEEDED
            else -> IconHealth.MODULE_MISSING
        }
        else -> IconHealth.FAILED_OTHER
    }
}
