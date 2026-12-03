# Future idea: unified single-pass preparse + persistent disk cache

Status: IDEA ONLY (recorded 2026-12-03 at pen's request). Not investigated,
not approved, no work started. All effect numbers below are hypotheses,
not measurements. Any future work starts with desk research and a
GO / NO-GO estimate, per the research-first rule.

## Background

AtmMemOpt today optimises per module: interning / caching (M12, M28, ...),
parallel decode (M32), in-JVM recipe memoisation (M35), and parallel
prepare-phase preparse for DataMaps (M46), Advancements (M47) and Tags
(M48). Measured so far (pen's machine, ATM10): JEI filter 15.9 s -> 0.815 s,
recipe apply 17.2 s -> a few seconds, heap 8.9 GB -> 7.6 GB.

The remaining inefficiency is between modules, not inside them.

## Idea 1: unified single-pass preparse (fusion of existing modules)

M32/M35 and M46/M47/M48 each open and Gson-parse the same resource files
independently (real-data corpus: 16,351 JSON files across 76 mod JARs,
Wave 28). A single pipeline that parses each file once and fans the
resulting JsonElement out to all consumers could remove the duplicated
parse passes. Hypothesis: 1.3x-1.5x on reload-related time, on top of the
existing parallelisation.

## Idea 2: persistent disk cache (extension of M35)

M35 memoises decoded recipes inside one JVM run. Extend that idea across
launches, ccache / build-cache style:

- Key: file content SHA-256 + mod id@version set + bound tag contents +
  KubeJS server_scripts hash (the M35 global-key design is the starting
  point), plus config digest.
- Value: the pre-parsed layer only (JsonElement / TagFile level), not
  decoded game objects, which are not generically serialisable.
- Invalidation: any key mismatch falls back to the normal vanilla path
  (fail closed). Parity is checkable with the existing fingerprint
  mechanism (recipeFp / tagFp in /atmmemopt status).

Hypothesis: on a cache hit the parse segment drops 80-90%, so warm
starts / world re-entry could approach 2x for the reload segment as a
whole when combined with Idea 1. First (cold) launch is unchanged.

## Idea 3 (26.x port only): platform shift

On the Java 25 port (AtmMemOpt-26): Compact Object Headers (JEP 519,
roughly 10-15% heap) and Project Leyden AOT cache come from the platform.
Not 2x alone, but they raise the base efficiency of Ideas 1-2.

## Known non-starters

- Deferred model baking (old candidate C-02) and FastSuite-style work
  (C-04) were already checked and skipped: they duplicate ModernFix /
  in-pack mods.
- Engine rewrites (chunk / lighting / tick, C2ME / ScalableLux class)
  stay out of scope: world-corruption risk conflicts with the
  correctness-first rule.

## Open questions for any future investigation

1. What share of reload time is duplicated parsing across M32/M46/M47/M48?
2. What cache hit rate would pen's real usage (same pack, repeated
   launches) actually produce?
3. Does any existing 1.21.1 NeoForge mod already ship a persistent
   resource cache that would make this a duplicate?
