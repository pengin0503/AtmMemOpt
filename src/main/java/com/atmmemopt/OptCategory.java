package com.atmmemopt;

/**
 * Top-level 6-category grouping for all AtmMemOpt features:
 * RAM / GPU / CPU / LOAD / IO / DIAG.
 */
public enum OptCategory {
    RAM("RAM", "enableRamOptimizations", "Memory & GC Optimization"),
    GPU("GPU", "enableGpuOptimizations", "Rendering & Shader Optimization"),
    CPU("CPU", "enableCpuOptimizations", "Server TPS & Tick Optimization"),
    LOAD("LOAD", "enableLoadOptimizations", "Startup, Reload & JEI Acceleration"),
    IO("IO", "enableIoOptimizations", "Storage & Disk I/O Optimization"),
    DIAG("DIAG", "enableDiagnostics", "Diagnostics & Profiling");

    private final String label;
    private final String configKey;
    private final String description;

    OptCategory(String label, String configKey, String description) {
        this.label = label;
        this.configKey = configKey;
        this.description = description;
    }

    public String label() {
        return label;
    }

    public String configKey() {
        return configKey;
    }

    public String description() {
        return description;
    }

    /** Maps internal module IDs to their top-level effect category. */
    public static OptCategory ofModule(String moduleId) {
        if (moduleId == null) {
            return DIAG;
        }
        return switch (moduleId) {
            case "M1", "M2", "M3", "M4", "M6", "M7", "M10", "M11", "M12", "M13",
                 "M14", "M15", "M16", "M22", "M27", "M28", "M40", "M40c" -> RAM;
            case "M9a", "M9b", "M9c", "M9d", "M39a", "M42" -> GPU;
            case "M20", "M21", "M30", "M41", "M45" -> CPU;
            case "M8a", "M8b", "M32", "M33", "M34", "M35", "M36", "M37", "M43", "M44", "M46",
                 "M47", "M48" -> LOAD;
            case "M29", "M38", "M38a", "M38b" -> IO;
            default -> DIAG; // M5, M8c, M24, M25, M26, M31
        };
    }
}
