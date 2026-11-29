package com.atmmemopt.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Wave 9: locks the recommended default values of the four changed config keys. */
class AtmMemOptConfigDefaultsTest {

    @Test
    void reloadProfilerDefaultOff() {
        assertEquals(false, AtmMemOptConfig.ENABLE_RELOAD_PROFILER.getDefault());
    }

    @Test
    void palettedContainerOptDefaultOff() {
        assertEquals(false, AtmMemOptConfig.ENABLE_PALETTED_CONTAINER_OPT.getDefault());
    }

    @Test
    void jeiUidCacheDefaultHasHeadroomForAtm10DistinctUids() {
        assertEquals(262144, AtmMemOptConfig.JEI_UID_CACHE_MAX_ENTRIES.getDefault());
    }

    @Test
    void jeiParallelAllowlistDefaultMatchesTheAuditedAtm10Namespaces() {
        assertEquals(
                "minecraft,farmersdelight,create,botanypots,xycraft_machines,irons_spellbooks,"
                        + "silentgear,generatorgalore,industrialforegoing,mekanism,ae2,enderio,"
                        + "immersiveengineering",
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());
    }
}
