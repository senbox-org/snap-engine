# snap-engine-utilities — fix plan

Source: adversarial review of all of `snap-engine-utilities` (5 reviewers, 2026-12-08, master `4fcf233df0`).
Every BLOCKER was re-read in the current source before being listed here. Line numbers refer to that commit.

## 0. Ground rules

- **Branch:** snap-engine `engine-utilities-fixes` off master. Leave the unrelated uncommitted
  `ceres-jai/.../ExpressionOpImage_1.java` change alone. Caller-side changes in microwave-toolbox go on a
  branch of the same name (checkout stays on master between sessions).
- **Test first:** every fix lands with a test that fails on the old code (say so in the commit message).
- **One commit per phase step** (P1a, P1b, …) so each can be reverted alone.
- **Output-changing fixes** (marked ⚠) change numbers that downstream regression tests may pin.
  After each such step, run the affected microwave-toolbox tests and re-baseline only where the old
  expectation encoded the bug; list every re-baselined test in §9.
- **Build:** `mvn -o -pl snap-engine-utilities -am install`, then `mvn -o test` in the affected
  microwave-toolbox modules. (Plain `-o`; do not pass `-Dmaven.repo.local`.)
- **After the last phase:** run a fresh `/adversarial-review` on the changed files, then fix what it finds (§8b).

Size: S ≤ ½ day, M ≤ 2 days, L > 2 days.

---

## Phase 1 — Fix the test harness first (the safety net for everything else)

**Why first:** `TestUtils.compareMetadata` cannot fail, so it would hide regressions from every later phase.

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P1a | `util/TestUtils.java:339-345` | Compare `expectedAttrib.getData()` with `result.getData()`, not the test value with itself. | Negative test: one differing attribute must throw. | S |
| P1b | `TestUtils.java:412, 469` | NaN-aware compare: NaN vs NaN is equal, NaN vs a number fails. Add a relative tolerance alongside the absolute one. | NaN vs 1.0 fails; NaN vs NaN passes. | S |
| P1c | `TestUtils.java:148, 65` | Remove the dead `FailOnAllNoData` gate. With `verifyBandData`, actually check for at least one non-no-data pixel. | A product with an all-no-data band fails. | S |
| P1d | `TestUtils.java:385-392, 432-453` | Compare all bands. Sample a stratified grid (corners, edges, centre) instead of one 50×50 window at (40,40). Handle products smaller than 90 px. Dispose the expected product. Null-check `reader2`. | A 60×60 product works; a mismatch on band 2 is detected. | M |
| P1e | `TestUtils.java:327, 303` | Don't sort the caller's exemption list in place. A missing attribute must fail and must not default to 0. | — | S |
| P1f | Existing tests | Fix the tests that check nothing: `TestInputProductValidator` (add `fail()`, fix the message string, synthetic product so it isn't skipped), `TestOperatorUtils.test_addSelectedBands_handles_mismatched…` (stub the right call), `TileGeoreferencingTest` (assert values), `TestSettings` (JUnit asserts, not `assert`). | — | M |

**Fallout:** only 4 test classes call `compareProducts` (3 in `rstb-op-polarimetric-tools`, 1 in snap-core;
the review's "~15" was an overcount). Run them; any new failure is a real metadata difference to triage, not to suppress.

---

## Phase 2 — Security

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P2a | New helper `util/PathUtils.resolveWithin(Path base, String entryName)` | Normalise the path and reject results that are absolute, contain `..`, or escape `base` (IOException). | Unit tests: `../x`, `/abs`, `C:\x`, `a/../../x`, `a/./b`. | S |
| P2b | `ZipUtils.java:153`, `FileHelper.java:217`, `VirtualDirTgz.java:193-214`, `AbstractVirtualPath` `resolve(child)` | Route every archive-entry → file mapping through P2a. | Zip and tar fixtures with a `../evil` entry: nothing is written outside the destination, and the call throws. | S |
| P2c | Same extract paths | Add a zip/tar bomb guard: configurable maximum total extracted bytes and entry count (default e.g. 64 GB / 1 M entries, via a `snap.engine.archive.*` property). | Small fixture with the limit set low. | S |
| P2d | `snap-core/.../dataop/downloadable/XMLSupport.java:61-90` (cross-module, 30 callers) | Harden `DocumentBuilderFactory`: turn off external general and parameter entities and `load-external-dtd`, set `ACCESS_EXTERNAL_DTD/SCHEMA = ""`, and turn on `FEATURE_SECURE_PROCESSING`. **Do not** set `disallow-doctype-decl`: some product XMLs carry a DOCTYPE, and rejecting it would break readers. | An XXE fixture is not expanded. Product XMLs that have a DOCTYPE still load (run the reader tests). | S |
| P2e | `etc/snap.auxdata.properties` (both copies) + code defaults in callers | Switch `http://step.esa.int/...` to `https://`. Check each host answers on https first (step.esa.int already does, see the EGM2008 upload). Leave hosts without https as they are and list them in §9. Also sync the stale module copy with `snap-engine/etc`. | A properties test: no `http://step.esa.int`, and the two copies match. | S |
| P2f | `util/CryptoUtils.java` + `snap-product-library-v2/.../RepositoriesCredentialsPersistence.java:184-342` | **Per D1: document only.** Javadoc says obfuscation, not encryption. `decrypt` uses UTF-8 (not the platform charset). Use the `Cipher.*_MODE` constants. Stored format unchanged. | Round trip with non-ASCII text; a value stored by the old code still decrypts. | S |

---

## Phase 3 — Silent wrong science results ⚠

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P3a | `gpf/ReaderUtils.java:38` | Add `"MAY"` to `MONTHS`. | `getTime` on `21-MAY-2020 10:00:00.000000` with the RISAT format. | S |
| P3b | `datamodel/AbstractMetadata.java:576-583` | Fallback: keep the `.`, strip non-digits from the fraction, truncate or round the fraction to 6 digits, then parse. On failure, log WARNING with the input and return a **new** "no metadata" instance (also P5f). Also accept ISO `…T…Z`/offset in `parseUTC(String, DateFormat)` (`:592-608`), and drop the duplicate retry and the `catch Throwable`. | Table test: 3/6/7/9 fraction digits, the ERS `.123-456` form, ISO with `Z` and `+01:00`, garbage input. | S |
| P3c | `gpf/TileGeoreferencing.java:112-114, 126-130` | Bounds check `0 ≤ xx < width && 0 ≤ yy < height`. In the PixelPos overload use `floor`, not an `(int)` cast, and make cached and uncached paths agree on the pixel-centre convention. Null-check `lonTPG` (`:78-82`). Stop `getPixelPos` mutating the caller's GeoPos. Log interpolation failure once at WARNING. | Query `x1+width`, a negative x, fractional and negative PixelPos; cached vs uncached agree within 1e-9°. | S |
| P3d | `eo/GeoUtils.java:160-202` | Remove the `(float)` casts. Use `atan2(y, x)` for lon and `atan2` for lat. Handle exact poles (lon = 0, lat = ±90). Re-baseline `GeoUtilsTest`. | Round trip geo2xyz→xyz2geo < 1e-9° over a grid including the poles and ±180. | S ⚠ |
| P3e | `GeoUtils.vincenty_*` (`:346, :439`) | Replace with an ellipsoidal inverse/direct solution (GeoTools `GeodeticCalculator` on WGS84, already on the classpath via snap-core). Remove the `-1` heading sentinel for near-coincident points (return heading 0 / NaN explicitly). Keep the method names. | Known geodesic test vectors (Karney / GeographicLib), coincident and antipodal points. | M ⚠ |
| P3f | `gpf/FilterWindow.java:111-136` | Clamp: `sx0 = max(x0-half, 0)`, `sx1 = min(x0+w+half, width)`. Validate window strings and throw on unknown or null. | Width 1027, half 5: the penultimate tile gets a 3-column right margin. Tiled result equals untiled. | S ⚠ |
| P3g | `ReaderUtils.java:77-78, 114, 126` | Use the `INTENSITY_DB` unit on the dB band. No-data when **both** I and Q equal no-data. Escape band names with `BandArithmetic.createExternalName`. | Expression and unit assertions; I = 0, Q ≠ 0 is valid. | S ⚠ |
| P3h | `ReaderUtils.addGeoCoding` (`:170, :203`) | Subsampling `(W-1)/(grid-1)` so the last tie point lands on pixel W-0.5, not W+0.5. | Corner geo-positions match the input corners. | S ⚠ |
| P3i | `datamodel/Unit.java:~80-110` | Order checks most-specific first (`abs_phase` before `phase`; `centimeters`/`micrometers`/`nanometers` before `meters`; `nanoseconds` before `ns`). Match on exact or token, not `contains`. Use `Locale.ROOT`. | One assertion per constant. | S |
| P3j | `util/VectorUtils.java:168-174` | Don't quantise class labels. A double with an integer value (`1.0`) maps to the same label as int `1`. Keep real fractional values as their own label. One padding scheme. Close the FeatureIterator (`:83/155/167`); throw a clear error on empty collections. Fix the CRS overload of `getPolygonsForOneRectangle` (use `bbox2`) or remove it. | Labels 1.0/2.0/3.0 stay distinct. Empty node → clear exception. | S ⚠ |
| P3k | `gpf/StackUtils.java` | `getProductTimes` (`:525`) uses `findSecondaryMetadataRoot` (legacy `Slave_Metadata`) and skips elements missing `first_line_time` with a warning. Band membership (`:237, 263, 356, 398, 489, 503`) uses exact token sets, not `String.contains`. `isReferenceBand` falls back like `getReferenceBandNames` when the list is empty. Null guards at `:308, :394, :403`. | Legacy stack → 2 times. `Sigma0_VV` is not a member of `Sigma0_VV_ref_01Jan2020`. Empty `Reference_bands`. | M ⚠ |
| P3l | `gpf/InputProductValidator.java:191-244` | `isFullPolSLC`: count **distinct** polarisations per stack member (4), not 8 bands. `isDebursted`: fail closed for S1 with missing annotation, and handle RS2 TOPS explicitly. Guard null `swathTiming`/`burstList`/`count`. Throw OperatorException, not IllegalArgumentException, for missing attributes. | A dual-pol two-date stack is not full-pol. A 2-date quad-pol stack is. Missing annotation → not debursted. | S |
| P3m | `gpf/OperatorUtils.java:134-165` | `getPolarizationFromBandName`: token-based parse. Derived names holding two polarisations (ratios) return null instead of throwing. `getPolarisations` skips them. `Locale.ROOT`. | `Sigma0_VH_div_Sigma0_VV` → null; `_rvi` is not `rv`. | S |
| P3n | `OperatorUtils.computeImageGeoBoundary(Product[], …)` (`:668-705`) | Antimeridian handling like the single-product version (`:481`). Null-geocoding check. All-NaN corners → OperatorException. | Two products at 179° and −179° → width of about 2°, not 358°. | S ⚠ |
| P3o | `gpf/CommonReaders.java:55-116` | One routing function shared by `readCommonProductReader` and `findCommonProductFormat`. CSK prefix `csk` (matches `CSKS1…4_`). Only return `CosmoSkymedGDAL` when that plug-in is registered, otherwise GeoTIFF. Match `.tif`/`.tiff`. | CSG and CSKS2 `.tif` → COSMO reader when registered, GeoTIFF when not. | S |
| P3p | `eo/LocalGeometry` callers | With P3c, out-of-tile neighbours fall back to the exact geocoding, so `SARSimulationOp:790` is correct. No change there; add a regression test on the last tile column. | — | S |

---

## Phase 4 — Archives, VFS and downloads (data loss, leaks, wrong files)

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P4a | `dataio/VirtualDirTgz.java` | `lastIndexOf` (`:200`), or better build the target as `resolveWithin(extractDir, entryName)` directly. `exists(s)` checks the entry (`:142`). Make `ensureUnpacked` synchronized; extract into a staging dir and publish it only on success. Handle symlink and hard-link entries (resolve within the root, or skip with a warning). `listAll(Pattern...)` applies the patterns (`:317`). Don't swallow IOException in listing. Remove the dead `longLink` code. Own the extract dir only when this class created it (`:178`). | `abc/c` vs `a/c`; `exists("nope")` → false; concurrent `getFile`; failure mid-extract → next call retries; pattern filtering. | M |
| P4b | `dataio/VirtualDirEx.java:276-283` | Inner tar: unpack into a **child** temp dir owned by the inner instance, and don't register a cleaner on the outer temp dir. Prefix inner names with the tar's path. Route `.gz` that is not `.tar.gz` to a single-file gunzip handler. Map `.tbz/.tbz2/.tar.bz2/.tar.xz` correctly (`:52-61`). Fix the `listAll()` self-recursion (`:226`). | Inner tar listed, then GC, then the outer temp files still exist; plain `x.gz`; `.tar.bz2`. | M |
| P4c | `dataio/VirtualDirWrapper.java:123-205, 301-326` | Use `/` or `File.separator` correctly on all OSes. No `substring(lastIndexOf('.'))` without a guard. Throw FileNotFoundException when not found. `findKeyFile` populates the map itself, keys on the relative path, and drops the `startsWith` fuzzy match. | Linux-style nested lookup; name without a `.`. | S |
| P4d | `commons/VirtualZipPath.java`, `AbstractVirtualPath.java` | Open one ZipFileSystem per instance (lazy, closed in `close()`). `getFile` on a directory entry extracts the directory or throws a clear IOException. `buildPath` must not return a path on a closed FS. Synchronise lazy temp-dir creation. Copy to temp, then atomic move. | Directory `getFile`; concurrent `getFile` of the same entry. | M |
| P4e | `util/ZipUtils.java` | Close `ZipFile` in `findInZip`/`getRootFolder` (`:75, :93`). `createDirectories(parent)` before writing (`:155`). The exists check uses the written path; write to temp and rename (no truncated leftovers). Flatten mode: detect name collisions and throw. `isValid` checks the central directory only (no full inflate). 64 KB buffers. | Zip without directory entries; Windows delete-after-`findInZip`; flatten collision. | S |
| P4f | `download/DownloadableContentImpl.java` | `getRemoteHttpFile` propagates failure, and `saveNewVersion` runs only after a verified download (`:115-118, :228-235`). `getFileFromZip` writes to `name.part` and renames only after a complete copy; never delete `dataFile` unless this class downloaded it (`:356-387`). Version file per instance (`remote_<name>_contentVersion.txt`). Transient errors don't set `remoteFileExists=false` permanently. Check the HTTP status and follow http→https redirects. Optional SHA-256 when the server publishes one. | Fault-injection tests: download fails → version unchanged and retried next time; entry missing → no cache file; two instances in one folder. Rewrite `DownloadFileTest.testMissingRemoteFileGivesNull`. | M |
| P4g | `util/FileIOUtils.java:84-91` | Try `ATOMIC_MOVE` and fall back to copy+delete on `AtomicMoveNotSupportedException`. Don't follow links in move mode. Propagate NoSuchFile/AlreadyExists. Use `Pattern.quote`/`Matcher.quoteReplacement` in text replace (`:57`), and UTF-8. | Cross-volume move (temp dir on another root if available, else a mocked FS provider). | S |
| P4h | `util/PathUtils.java:142` | Guard the no-extension case. | `"README"` → `"README"`. | S |
| P4i | `file/FileHelper.java` (@Deprecated) | After P2b, drop the `wasSymlink` heuristic (false positives, writes beside the source zip). | — | S |

---

## Phase 5 — Metadata model

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P5a | `datamodel/AbstractMetadata.java:700-716` | `patchMissingMetadata`: save and restore `product.isModified()` instead of forcing `false`. Write `METADATA_VERSION` after patching (one-time cost). Patch the missing elements too (`Orbit_State_Vectors`, `SRGR_Coefficients`, `Doppler_Centroid_Coefficients`). | Modified flag preserved; second call does no work; a legacy product gets the elements. | S |
| P5b | `AbstractMetadata.java:806-961` | `getOrbitStateVectors` iterates over the child elements (tolerates gaps) and sorts by time. Getters return an empty array, and setters create the element, when it is missing. `getSRGRCoefficients` defaults `ground_range_origin`. Remove the spurious `throws Exception`. | Gap in vector names; missing elements; unsorted input. | S |
| P5c | `AbstractMetadata.java:485-568` | Consistent `setAttribute`: create when missing for all types. Type mismatch → IllegalArgumentException with the attribute name. `setAttribute(int)` widens or throws instead of truncating into UINT8. Log via `SystemUtils.LOG`. | 99999 into a flag throws; missing int attribute is created. | S |
| P5d | `AbstractMetadata.java:637-645` | `hasAbstractedMetadata` accepts the legacy "Abstracted Metadata" root. Rename legacy `Master_bands`/`Slave_bands` regardless of the `Slave_Metadata` root. | — | S |
| P5e | `metadata/AbstractMetadataIO.java:111-240` | Per-attribute try/catch with WARNING (one bad value must not abort the load). Null-safe `type`. Parse array values element by element (comma/space). `Long` for large ints. Load `Original_Product_Metadata` into its own root. `parseTiePointGrids`: guards for empty grids and missing `value`. `setGeoCoding` only when lat/lon grids were added; match exact names. | Save→Load round trip (arrays, UTC, all types); missing `type`; bad value skipped. | M |
| P5f | `AbstractMetadata.java:46` | `NO_METADATA_UTC` must not be shared mutable: return a fresh instance from `parseUTC` and the getters, and keep the constant only for equality checks (`isNoData(UTC)`). | Mutating a returned value does not change the constant. | S |
| P5g | `datamodel/metadata/AbstractMetadata*.java` (Base, SAR, Optical, Band, Interface) | **Decision D3.** Recommended: no caller outside the module uses them (only `AbstractMetadataIO`, which depends on the datamodel class). Mark them `@Deprecated(forRemoval = true)` and fix the one live hazard: `addAbstractedMetadataHeader` must not reassign `absRoot` to the temp tree (`metadata/AbstractMetadata.java:151-156`); also apply the P5a modified-flag fix in Base. Remove in the next major release. | `TestAbstractMetadata`: a 7.0 product reads and writes through to the product. | S |
| P5h | NO_METADATA = 99999 | **Not changed.** The sentinel is used across the whole toolbox. Document it in the class javadoc, and make `getAttributeInt/Double` messages say "has the NO_METADATA sentinel". (Real 99999 values: record in §9 as a known limitation.) | — | — |

---

## Phase 6 — Config, readers and helpers

| ID | Where | Fix | Test | Size |
|---|---|---|---|---|
| P6a | `util/Settings.java:45-64` | `getPath(tag)` throws a clear exception (or returns null — check the callers) for a missing key instead of returning `/`. Add the missing `OrbitFiles.prareFTP_ERS1/2_remotePath` keys (or fix `PrareOrbitFile`). Honour `-Dkey` in `get(key)` the same way as `get(key, def)`, with `${}` expansion. Put `AuxDataPath` only when the user hasn't set it. | Missing key; `-D` override through both overloads; user `AuxDataPath` kept. | S |
| P6b | `snap-runtime/.../EnginePreferences.resolveValue` (cross-module) | Variable-expansion cycle guard (visited set plus a depth limit) → IllegalStateException naming the cycle. | `a=${b}`, `b=${a}`; `a=x${a}`. | S |
| P6c | `util/ResourceUtils.java:36-66` | `loadProperties(String)`: an absolute or existing filesystem path loads from the filesystem; otherwise it is a module resource. `loadProperties(InputStream)` propagates IOException. `deleteFile` uses `Files.walkFileTree` without following links. | Absolute path while running from a jar (test with a zipfs code base); a symlink inside the tree is not followed. | S |
| P6d | `dataio/readers/BaseProductReaderPlugIn.java:51-136` | Make the cache a `ConcurrentHashMap` keyed by (absolute path, mtime, size), bounded LRU. Wrap the whole qualification body so nothing escapes (catch Exception, not Throwable). Close the VirtualDir (try-with-resources). `relativize` in `listFiles` (`:206`). Synchronise the file-filter map. Atomic palette copy. | Replaced archive is re-listed; malformed zip → UNABLE, not an exception; concurrent calls. | M |
| P6e | `dataio/readers/ProductContentEnforcer.java:103-156` | Drop `toLowerCase()` (the patterns are already CASE_INSENSITIVE); else use `Locale.ROOT`. Return a copy from `getMinimalFilePatternList`, never null. | Run under `Locale.forLanguageTag("tr")`. | S |
| P6f | `OperatorUtils.getSourceBands` (`:386-391`) | **Per D2: warn and continue.** Log a WARNING per missing name (band + product). Correct the javadoc (drop `@throws`). | Missing name → result without it, and one WARNING logged. | S |
| P6g | `OperatorUtils.addSelectedBands` (`:518-582`) | Null-check `absRoot`. Support imaginary-before-real ordering. Check that I and Q share a polarisation and suffix. Don't relabel a null unit as amplitude. Remove the unreachable `isPolsar` branch. Widen int16 I/Q to FLOAT32, not INT32. | Imaginary first; mismatched I/Q pair → error. | S |
| P6h | `OperatorUtils` minors | `getAllTileRectangles` margin edge case; `addGeoCoding` subsampling ≥ 1; `getTargetDimensions` compares width and height; `catchOperatorException` logs via LOG and rethrows Errors. | — | S |
| P6i | `gpf/TestProcessor.java:147-167, 308-311`; `gpf/RecursiveProcessor.java:47-60` | Choose the reader per file (reset each iteration). Dispose products and operators. Unique temp output name. Null-safe message check. | Folder with two formats → both processed. | S |
| P6j | `util/Maths.java:205-212, 296-306` | `lagrangeWeight`: throw on out-of-range input (no caller relies on extrapolation). `lagrangeEightOrderInterpolation`: assert length 9. Restore the bicubic shape checks. | Lagrange tests including the throw. | S |
| P6k | `util/ProductFunctions.java:87-98, 220-239` | Make the recursive scan actually recurse (include folders). Fix the statistics string (brackets, GiB vs GB). `LC8` match in lower case. | — | S |
| P6l | `ReaderUtils` minors | `getLineTimeInterval` with height 1; `findExtensionForFormat` with an unknown format; `getPathFromInput` must not throw from qualification. | — | S |

---

## Phase 7 — Performance and memory (after correctness, measured)

| ID | Item | Measure |
|---|---|---|
| P7a | `VirtualDirTgz`: index the archive once (entry → offset for uncompressed tar; for tgz, extract on demand, stopping at the requested entry) instead of full extraction on first access and re-gunzip per listing. | First `getFile` of a small manifest from a multi-GB `.tar.gz`: time and temp bytes. |
| P7b | Reader probing: zips listed from the central directory (`ZipFile`, not a zipfs walk). Tgz probing reads only the header block(s). No VFS full download during `getDecodeQualification` — list remotely, or qualify by name. | Probe time over a folder of 50 products. |
| P7c | `VirtualZipPath`: one FS per instance (P4d). | Calls per `getFile` before and after. |
| P7d | Allocations in the hot path: `LocalGeometry` and `GeoPos` per pixel in terrain correction; `weights()` arrays and per-cell arrays in `CrsTileGeoPosInterpolator`; `new PixelPos` on the `TileGeoreferencing` fallback. | JFR allocation profile on one TC tile. |
| P7e | `StackUtils`: precompute a `Set<String>` of secondary band names per product during initialize (P3k makes this natural). | 100-date stack initialize time. |

---

## Phase 8 — Test gaps not already covered above

- `CrsTileGeoPosInterpolator`: a case that actually runs refinement (e.g. a Lambert or polar-stereographic tile
  sized so cells split but stay finite); NaN or out-of-domain corners (orthographic disk edge); `interpolate=false`;
  `computePixels` throwing → fallback. Fix `utmTileSpanningZoneEdge`, which claims to force refinement but goes all-exact.
- `GeoUtils.computeAccurateXYZ`: convergence and a singular Jacobian (throw a clear exception, log non-convergence).
- Unit tests for classes with none: ZipUtils, FileIOUtils, PathUtils, VirtualZipPath, VirtualDirPath, CommonReaders,
  ReaderUtils, BaseProductReaderPlugIn, ProductContentEnforcer, CryptoUtils, VectorUtils, ResourceUtils,
  ProductFunctions, FilterWindow, LocalGeometry, Unit, datamodel `AbstractMetadata`, AbstractMetadataIO.

---

## Decisions (Luis, 2026-12-08)

- **D1 — credential storage (P2f): leave as-is and document.** P2f shrinks to: javadoc on `CryptoUtils` and
  `RepositoriesCredentialsPersistence` stating this is obfuscation, not encryption (the key is derived from the
  repository name stored beside it), so the credentials file must be protected by file permissions. Also fix the
  platform-charset `new String(...)` in `decrypt` (use UTF-8) and replace the magic `init(1/2)` with the
  `Cipher.ENCRYPT_MODE/DECRYPT_MODE` constants. These two changes don't change the stored values. Size S.
- **D2 — `getSourceBands` with a missing band (P6f): log a WARNING and continue.** Fix the javadoc to match
  (no `@throws`). Log once per missing name, naming the band and the product. The existing "no bands at all"
  error in `addSelectedBands` stays.
- **D3 — parallel `datamodel/metadata/AbstractMetadata*` API (P5g): deprecate for removal + minimal fix**, as written in P5g.
- **D4 — output-changing fixes (⚠): all in this pass**, re-baselining only the tests whose expectation encoded the bug; list each one in §9.

## Order and estimate

P1 → P2 → P3 → P4 → P5 → P6 → P7, with P8 tests written alongside each step. Roughly:
P1 2 d, P2 2-3 d, P3 4-5 d, P4 4 d, P5 2-3 d, P6 3 d, P7 3 d → **about 4 weeks** of focused work, plus a review round.

## §9 Implementation notes

### 2026-12-09: first pass (branch `engine-utilities-fixes`; microwave-toolbox branch of the same name)

**Order changes**
- P4a (VirtualDirTgz), P4b (inner tar, routing), P4e (ZipUtils), P4h (PathUtils) and P4i (FileHelper) were done together with P2a-c. They touch the same code as the containment fix.
- P6l (ReaderUtils minors) went in with P3h.

**Deviations from the plan**
- **P1c:** the all-no-data check counts only NaN and the band's declared no-data value. Zero is data, because a log ratio of identical images is legitimately all zero (`TestChangeDetectionOp`). `TestProcessor` skips the check when the source subset itself holds no data, as with a fixed 100×100 subset in the zero border of an S1 GRD or ASAR WSM scene.
- **P3c:** `getGeoPos(PixelPos)` treats the position as a pixel index (floor) everywhere and returns the pixel-centre value. That is what its callers pass, and the cached path already did it.
- **P3j:** genuinely fractional label values keep the old 10-step binning, so continuous attributes still group. Integer-valued doubles are labels of their own.
- **P3l:** a Sentinel-1 product without annotation metadata is still treated as "not a burst product", because there is no evidence either way. It is now logged.
- **P3m:** `getPolarizationFromBandName` keeps throwing for names that hold several polarisations; that is a documented and tested contract. `getPolarisations` skips those bands instead.
- **P3n:** the multi-product boundary returns 0..360 longitudes across the antimeridian, the same convention as the single-product version. MosaicOp across the antimeridian has not been checked end to end with real data.
- **P4b:** names inside a tar inside a zip are listed relative to the tar, as before. The planned tar-path prefix could break reader pattern matching.
- **P4c:** the Deimos truncated-name fuzzy match is kept; a comment says those products need it.
- **P4d:**
  - `VirtualZipPath` still opens a zip filesystem per call; a long-lived one would keep the file locked on Windows until close.
  - `buildPath` on a closed filesystem is kept. Its only caller (the S2 `VirtualPath`) does pure path manipulation, which works on a closed filesystem.
- **P4f:** the public `getRemoteHttpFile` keeps returning null on failure, because the EGM96/EGM2008 loaders and others rely on it. The internal download path propagates errors.
- **P5h:** the 99999 `NO_METADATA` marker is unchanged and documented.
- **P6a:** a missing key in `Settings.getPath` gives "" plus a one-time warning, not an exception. The PRARE orbit code reads two FTP keys that `snap.auxdata.properties` never set; microwave-toolbox now skips that FTP fallback when its key is empty.
- **P6g:** a band without unit is still labelled amplitude in `addSelectedBands`, to avoid changing operators that rely on it.
- **P6j:** `lagrangeWeight` extrapolates with the same polynomial instead of throwing.

**Output changes (D4) and re-baselined tests**
- `GeoUtilsTest.testXyz2Geo*` asserted float-truncated values. It is now a double-precision round trip.
- microwave-toolbox `TestUmbraSICDNativeProductReaderSynthetic.reversedColumnGeoCodingIsMirroredInY` encoded the old tie-point overshoot ([0.5, H+0.5], mirror H+1-y). With P3h the mirror is H-y.
- microwave-toolbox calibrators copied abs_phase bands because Unit reported them as PHASE. Now that Unit returns ABS_PHASE, they explicitly pass ABS_PHASE through too.
- **Intensity data type:** `addSelectedBands` now makes intensity bands of int8/int16 complex data FLOAT32 (INT32 overflowed).

**Hosts and data**
- Every step.esa.int auxdata URL answered on https (checked 2026-12-08). The FTP hosts `xftp.jrc.it` and `dutlru2.lr.tudelft.nl` are unchanged.
- TestSentinel1ProductReader fails in this environment because two WV test products (`S1/OCN/*.SAFE.zip`) are not in the local test data. This is unrelated to these changes.

**Phase 7 (performance): assessed and deferred, with reasons**
- **Already done in other phases:**
  - `ZipFile` is closed after every reader probe.
  - The `ZipUtils.isValid` check reads only the central directory.
  - The reader-probe cache works across plug-ins.
  - `patchMissingMetadata` runs once, not per call.
  - The TGZ entry index is built once.
- **P7a (TGZ on-demand extraction):** a compressed tar has no random access. The first `getFile` still extracts everything; later lookups are free. Extracting per entry would rescan the stream per file. Deferred.
- **P7b (probe via the central directory):** a zip filesystem walk costs about the same as `ZipFile` once opened, and the walk's directory-pruning semantics differ. The real cost is the remote VFS download in `FileUtils.getCachedFile`, which lives in snap-core. Deferred.
- **P7c:** see P4d.
- **P7d:** the interpolator's 3-element weight arrays don't escape and the JIT removes them; the review itself rated this negligible. `LocalGeometry` allocations are small.
- **P7e:** deferred until a profile shows `isSecondaryBand` in initialize.

**Known limitations, left as they are**
- The symbolic-link test of `ResourceUtils.deleteFile` is skipped on Windows accounts that may not create links.
- `CrsGeoCoding` refuses images that extend past the projection domain, so the interpolator's NaN-island case is not reachable through it. No test was added.
- optical-toolbox has its own copies of `VirtualDirEx`, `VirtualDirTgz`, `BaseProductReaderPlugIn` and `ProductContentEnforcer` (eu.esa.opt.*) with the same Tar Slip, inner-tar cleaner and locale bugs. They are not changed here.
- `QuicklookGenerator.java:266` (snap-core) still calls `FastMath.sin`.

### 2026-12-09: review round 2 (3 reviewers) and its fixes

**Fixed**
- **MAJOR, `AbstractMetadataIO.Load` into the metadata root:** this nested `Original_Product_Metadata` twice after P5e. It broke five microwave-toolbox thermal-noise test classes that load `metadata.xml` into the root. Loading into the root behaves as before now; with the abstracted metadata as target, the original metadata still gets its own root.
- **MAJOR, downloads:** a recorded version blocked a new download forever once the archive was gone (discarded, renamed to *.corrupt, or deleted). The version now counts only while the archive exists.
- **MAJOR, `VirtualDirTgz`:** `getFile` after `close()` extracted again into a temporary folder that nothing deleted. A closed instance now throws.
- **Minor:**
  - `.part` temporary names are short, so entries with names close to 255 characters still extract.
  - `ZipUtils` reports an entry name that is invalid on this file system as an IOException.
  - `ResourceUtils.deleteFile` continues past a locked file.
  - The subset `.data` folder is removed on exit.
  - `scanForValidProducts` skips DIMAP `.data` folders and links.
  - `ReaderUtils.getTime` keeps positive UTC offsets (the `+` became a space: 1 h wrong).
  - `getAllTileRectangles` returns the whole image when the margins cover it, as before.
  - `millimeters` and `kilometers` are no longer METERS.
  - The phase band expression is escaped.
  - Archive extensions are lower-cased with `Locale.ROOT`.
  - The `parseUTC` and `xyz2geo` javadocs were corrected.

**Recorded, not changed**
- **P3l deviation:** `isFullPolSLC` still requires a single quad-pol product (8 complex bands, all four polarisations). A coregistered quad-pol stack fails `checkIfQuadPolSLC`, as before, because the polarimetric operators expect a single product. "RS2 TOPS" handling was not added: SNAP has no RS2 TOPS products.
- **Vincenty, nearly antipodal points:** these can fail to converge and return the last iterate. No caller uses such distances.
- **`parseUTC(text, format)`** tries ISO before the given format; a `yyyy-dd-MM` format would be misread, but none exists in the repos.
- **Extraction limits:** copies by `AbstractVirtualPath`, `getFileFromZip` and ceres `VirtualDir.Zip` have no byte limit. Their sources are local products or https auxdata.
- **Unchanged extract paths outside this module, same pattern:**
  - snap-core `eu.esa.snap.core.lib.FileHelper.unzip` (used for the bundled GDAL zip)
  - ceres `VirtualDir.java:306`
  - snap-watermask `ShapeFileRasterizer.java:249`
- **`http://step.esa.int` left in two places outside scope:** `WatermaskConstants.java:13` and `GPT.java:77`.
- **`NorthArrowComponent.java:78`** (microwave-toolbox) passes radians to `vincenty_direct`, which expects degrees. Pre-existing, outside scope.
- **Merge note:** microwave-toolbox `engine-utilities-fixes` must be merged together with this branch (calibrators and ABS_PHASE, the Umbra test, PRARE).

### 2026-12-09: downstream run (full microwave-toolbox suite against the final jars)

- **Deviation in P1c:** the all-no-data check of `verifyProduct(..., verifyBandData=true)` only logs a warning by default. It fails with `-Dsnap.test.failOnAllNoData=true`. As a hard failure it made the suite depend on the environment:
  - Terrain correction gives "no valid output, please verify the DEM" when DEM tiles cannot be downloaded offline.
  - ChangeDetectionOp declares 0 as the no-data value of `log_ratio`, so a no-change result is all no-data.
  The check itself now works (it was dead code before).
- **Re-baselined:** microwave-toolbox `TestCreateStackOp.testCreateStackMaxExtent`, `pixels[100]` 94.68987 → 94.64038. `Resolution` measures pixel spacing with the now-ellipsoidal Vincenty (P3e).
- **P6h correction:** `OperatorUtils.addGeoCoding` keeps whole-pixel tie-point spacing, at least 1. The exact fraction changed CreateStack outputs; only the 0 spacing on small scenes was a bug.
- **Failures that remain, all pre-existing or exposed by the stricter harness; none caused by this branch's code changes:**
  - **TestSentinel1ProductReader WV_SLC_ZIP / WV_OCN_ZIP:** the two products are missing from the local test data.
  - **Polarimetric and classification stack tests:**
    - Affected: TestPolarimetricDecompositionOp *Stack, TestPolarimetricMatricesOp.testQuadPolStack, TestOrientationAngleOp, TestPolarimetricSpeckleFilterOp *Stack and TestClassifcationOp.
    - The tests expect dates 13Jun2012/07Jul2012/17Sep2012, but the local `QuadPolStack/RS2-Quad_Pol_Stack.dim` holds 2009/2010 dates. They fail on master's jar too.
  - **TestPolarimetricDecompositionOp.testFreemanDecomposition / testYamaguchiDecomposition:**
    - `compareProducts` now compares every band at nine windows, including the corners (P1d), and finds e.g. Freeman_dbl_r at (0,0) 60.98 vs 60.33 expected.
    - The old check looked only at band 0 in one window at (40,40).
    - Decomposition uses none of the changed edge code, so the expected files' border pixels need a look: regenerate them or accept them.
    - **Corrected in round 3: wrong; this branch caused it.** `QuadPolProcessor.computeSpanMinMax` calls `OperatorUtils.getAllTileRectangles` with margin 25.
      - This branch had made that call return the margin-reduced rectangle for images smaller than a tile: `[25,25,49,57]` instead of `[0,0,99,107]` for the 99×107 test image.
      - That changed the span min/max that `DecompositionBase.scaleDb` clamps to.
      - Master's behaviour is restored (see round 3), and the expected files stay as they are.
  - **Test{RangeDoppler,EllipsoidCorrectionRD,GeolocationGrid}Op.testProcessAllALOS:**
    - `ArrayIndexOutOfBoundsException` in `AlosPalsarProductDirectory.readTiePointGridRasterData:695` (microwave sar-io) while subsetting an ALOS product.
    - The harness now uses the right reader for each file (P6i); it used to reuse the first file's reader and skip this product.
    - Reader bug outside this module.
    - 2026-12-09: Luis is fixing it in a separate worktree. Not part of this branch.
    - **2026-12-09, corrected: false alarm.** The 03:32 run took sar-io from a stale `sar-io-15.0.0-SNAPSHOT.jar` in `E:/cache/.m2`, built 2026-11-20. In that jar, line 695 is the old `rangeDist[k]` read (93c3e56f9).
      - Commit 8a322ad98 (2026-11-25) already fixed sub-region tie-point reads; in the current source, line 695 is a `for` statement.
      - With `-pl sar-op-sar-processing -am`, `testProcessAllALOS` passes, both alone and as part of the whole `TestRangeDopplerOp` class. Nothing to fix.
      - Lesson: run downstream modules with `-am` or reinstall microwave jars first. The `.m2` sar-commons jar is also stale: it lacks `S1BistaticCorrection`.
  - **2026-12-09 re-run, after Luis updated the RS2 and S1 OCN test data:**
    - TestSentinel1ProductReader: 10 run, 0 failures, 1 skipped.
    - All rstb-op-polarimetric-tools stack tests pass.
    - TestClassifcationOp passes.
    - Still open: Freeman and Yamaguchi only.
  - **Minor, pre-existing, not changed:** `TestUtils.initAuxData` calls `propFile.toFile()`. That throws `UnsupportedOperationException` when the module base path is inside a jar (zipfs). The trace is printed and setup continues.

### 2026-12-09: review round 3 (5 reviewers) and its fixes

Commits 886d71d9a4..dca50a9982. Every fix comes with a test; the archive tests were also run against the previous code, where they fail.

**Fixed: blocker and majors**
- **BLOCKER, downloads were repeated on every call:**
  - A download that succeeded but gave an unusable archive (or a tile the reader can't open) was fetched again on every call. Land cover calls once per pixel.
  - Now any attempt that ends without a content file blocks retries for 60 s (`findFile`).
- **MAJOR, security, redirects:** `openFollowingRedirects` followed http redirects to `file:`, `jar:` and `ftp:`. A `file://host` redirect leaks NTLM credentials on Windows. Only http(s) targets are allowed now.
- **MAJOR, `getAllTileRectangles` (introduced by this branch):** it changed decomposition output for every image under 306 px. Master's whole-image result for images smaller than a tile is restored.
- **MAJOR, `TestUtils.valuesEqual`:** -Inf equalled any number through the infinite relative tolerance. An infinity now equals only itself.
- **MAJOR, `AbstractVirtualPath`:**
  - Use after close leaked a temp folder (same bug as `VirtualDirTgz` in round 2).
  - Its copies, including directory subtrees and VirtualDirEx's inner tar, had no extraction limits. They now count against `ExtractionLimits`.
- **MAJOR, `VirtualDirTgz`:** the entry index was unbounded, so probing a crafted archive could exhaust the heap. It now counts entries against `maxEntries`.
- **MAJOR, `PathUtils.resolveWithin`:** an `InvalidPathException` (Windows `a:b`, `<`) escaped as an unchecked exception. It is now an IOException.
- **MAJOR, test gaps:**
  - The new TestProcessorTest covers the reader per file, format, maxIteration, subset size, `hasData` and RecursiveProcessor disposal.
  - Tar-path limit tests added.

**Fixed: minors**
- `TestProcessor`:
  - The subset size check can now fire.
  - A reader is closed when reading fails, and the operator is disposed.
  - One shutdown hook for all subsets.
  - An unknown `format` skips the test; before, it processed every product with another reader (pre-existing).
- `TestUtils`:
  - `isAllNoData` uses the geophysical no-data value.
  - No NPE in the geocoding warning for in-memory products.
- Downloads:
  - Only HTTP 404/410 count as "not on the server".
  - The `remote_contentVersion.txt` copy is never reused.
  - The extracted cache file is refreshed when the archive is newer.
  - The cache folder name includes a hash of the content folder path.
  - The tests clean up the cache folders they create.
- `VirtualDirTgz`:
  - A damaged compressed header is an error, not a plain tar.
  - The archive is closed when opening fails.
  - A closed instance no longer lists or probes.
- `Locale.ROOT` for every case conversion in the module.
- `AbstractMetadataIO`: a nested original-metadata section loaded into the abstracted metadata is no longer nested twice.
- `addGeoCoding`: no NaN tie points for a 1-pixel-wide scene.
- `vincenty_inverse`: when it doesn't converge (nearly antipodal), it falls back to the spherical great circle and logs it once.

**Recorded, not changed (minor)**
- **ZipUtils:**
  - `unz*.part` files from a killed JVM stay behind. microwave `PrareOrbitReader` takes `listFiles()[0]` and could pick one up.
  - A same-size file from another archive version is kept.
  - Entries that differ only in case are a collision on Windows.
- **VirtualDirTgz:**
  - A failed extraction into a folder from `makeLocalTempFolder()` is not cleaned up.
  - `isCompressed()` is false for plain `.tar`.
- **VirtualDirWrapper:** the `findKeyFile` index can stay partial after a filtered `listAll`.
- **AbstractMetadata:**
  - `parseUTC(text, format)` tries ISO first.
  - Offsets outside the ISO forms are ignored.
  - ISO leap seconds give no-metadata.
  - `patchMissingMetadata` overwrites a newer metadata version.
  - `setAttribute(double)` and `setAttribute(int)` don't widen consistently.
  - An orbit vector without `time` throws.
  - The caller's `DateFormat` is used without a copy.
- **AbstractMetadataIO:**
  - Numeric loads narrow without a warning.
  - A bad tie-point number aborts the load.
  - Tie-point grids use offset 0 (pre-existing).
- **TestUtils:**
  - The pixel and metadata comparisons have no absolute tolerance near zero.
  - `compareProducts(target, path, …)` doesn't compare the band count.
  - `compareMetadata` checks only the top level.
- **Downloads:** a remote version update is not picked up while the archive exists (pre-existing). A caller can wait up to ~60 s when offline.
- **Others:**
  - `InputProductValidator.checkIfSourceBandsMatch` uses `getAttributeString` without a default.
  - `checkMission` throws an NPE when there is no abstracted metadata.
  - In `StackUtils`, the `isSecondaryBand` fallback for names without `_` is too broad.
  - The `VectorUtils` label format changed: space-padded instead of zero-padded.
  - `XMLSupport.SaveXML` writes in the platform charset (pre-existing).
  - A `TileGeoreferencing` caching failure logs SEVERE once per tile.

### 2026-12-09: review round 4 (3 reviewers) and its fixes

Commits 136e304537..(this note); microwave-toolbox 57a21a86e.

**Fixed: majors, each introduced or exposed by round 3**
- **Downloads:** after the retry delay, a failed instance never looked at the local folder again. The old `errorInLocalFile` skip meant it couldn't pick up a tile downloaded by another instance or installed by the user. Each attempt now checks the local folder first.
  - Two-instance and offline tests were added.
  - The remote version list goes to a temp file of its own, so no folder lock is held during network I/O.
  - The retry delay also applies after an `Error`.
- **Archive copy budget:** it applied for the instance's lifetime and counted re-copies again. VirtualDirEx re-copied the inner tar on every listing, so repeated `listAll` eventually returned `[]` and the instance became unusable.
  - The budget now applies per `getFile` request.
  - The inner tar copy stays in the temp folder until close.
- **xz:** `.xz`/`.txz` were routed to VirtualDirTgz, but the xz library is not on SNAP's class path, so they always failed with "Damaged archive". They are no longer routed (as on master), and the error says "Unable to decompress".

**Fixed: minors**
- **TestUtils:** no NPE in the "TPG differs" message.
- **TestProcessor:** the dead size check (`ProductSubsetBuilder` always returns the requested size here) is replaced by a comment.
- **Comments corrected:**
  - `AbstractMetadataIO.Save` never writes `Original_Product_Metadata`, so neither save path round-trips the original metadata (same as master).
  - The Vincenty fallback headings are approximate (distance within ~0.12%).
  - TestProcessorTest's scope is described accurately.
- **Test robustness:** `withLimits` restores earlier property values. The damaged-header test checks the message, and the copy-limit test checks that no `.part` file is left.
- **microwave `TestCalibrationOpenAll`:** uses the registered format names "ALOS-2 CEOS" and "JERS CEOS"; an unknown format now skips the test.

**Recorded, not changed**
- Extractions in `cache/<folder name>` from earlier releases (land cover can be GBs) are no longer used and stay on disk; the new folder is `cache/<folder name>-<hash>`. A one-off cleanup could be added to the installer or release notes.
- The cache freshness check uses mtime. An archive replaced by an older-dated copy keeps the stale extraction; a future mtime re-extracts per instance.
- `unrecoverableError` (FTP) is never reset (pre-existing).
- VirtualZipPath still allows `list`, `getInputStream` and `exists` after close; only copies are refused, so no temp files result.
- `close()` racing a running directory copy can leave an empty temp folder.
- VirtualDirTgz doesn't cache failed results: an over-limit archive is decompressed again on every call, under its lock.
- Multi-member gzip files are read only up to the first member (pre-existing).

### 2026-12-09: downstream runs after rounds 3 and 4
- **Full microwave-toolbox suite, round-3 jar:**
  - 3165 tests, 0 failures, 0 errors, 342 skipped, BUILD SUCCESS.
  - TestPolarimetricDecompositionOp (Freeman/Yamaguchi) passes against the existing expected files.
- **snap-engine snap-dem, snap-classification, snap-getasse30-dem, round-4 jar:** pass.
- **snap-land-cover, `FileLandCoverTileCacheTest.concurrentReadsKeepTheCacheBounded`:** intermittent, 2 failures in 5 runs. It comes from master, not this branch:
  - The test was added on master in SNAP-4395 (90c3a6be09, 2026-11-28).
  - This branch only changes URL strings in snap-land-cover.
  - The tile's sampling and line cache don't use `DownloadableContentImpl`; only the constructor calls `getContentFile()` once.
  - Cause: `FileLandCoverTile.updateCache` evicts inside the line factory, before `CachingObjectArray` stores the new line. Under concurrent misses, more lines can remain cached than the asserted `max + threads`.
  - Fix belongs to SNAP-4395: evict after the store, or loosen the bound. Not changed here.

### 2026-12-09: review round 5 (2 reviewers): no blocker or major

All round-4 fixes are verified correct and reachable. Minors, not changed:
- **Tests:**
  - `testCopiesAreLimited` does not really pin the per-request budget: after the first call, every `getFile` is a same-size skip.
  - `testRepeatedListingOfAnInnerTarKeepsWorking` fails only when both round-4 archive fixes are reverted, not when either one is.
  - `testRetryAfterTheDelayDownloads` also passes on round-3 code. The two pick-up tests do fail there.
  - The null-safe TPG message has no test.
  - No test covers a 404 tile after the delay (verified by repro: no network).
- **VirtualDirTgz (introduced in round 3):** a plain `.tar` whose first entry name starts with "BZh" is detected as bzip2 and now fails. Master read it as a plain tar. Fix: skip `detect` for `*.tar` names.
- **Downloads:**
  - On the first attempt, a local file that exists but can't be read now also tries the remote: misleading "Remote archive url not set" log; for STAC signed URLs, two pointless requests.
  - A permanently unreadable tile with no remote version list is downloaded again every 60 s.
  - 404 tiles lost the lock-free early return.
  - Randomly named `remote_*.txt` and `.part` files remain if the JVM is killed.
  - `remoteVersion` is not reset when the version list is missing (pre-existing).
- **The round-4 "pick up later" fix has no in-tree beneficiary:**
  - FileLandCoverTile reads its content once, in the constructor.
  - DownloadableArchive instances are used once.
  - `AbstractLandCoverModel`'s per-pixel path has no concrete subclass.
- **Pre-existing, outside this module:**
  - `FileLandCoverModel.loadProducts` leaves `null` tiles after an IOException, so `getLandCover` throws an NPE.
  - step.esa.int answers 404 for `.../Doris/vor/remote_contentVersion.txt`, so DORIS archives always count as new (as on master).
  - `dorisHTTP_vor_remotePath` has no trailing slash, so concatenated URLs are probably wrong.

### 2026-12-09: final downstream run (merged master, round-4 jar)
- master was merged into this branch (ee823d707f); 12 snap-core geocoding files, none in snap-engine-utilities.
- snap-engine-utilities: 249 tests, 0 failures, 3 skipped.
- Full microwave-toolbox suite (`engine-utilities-fixes`, 57a21a86e) against the merged jars: 3165 tests, 0 failures, 0 errors, 342 skipped, BUILD SUCCESS.
- The run before this one showed 118 `NoClassDefFound` errors. They came from snap-core and ceres being reinstalled during the run (the merge), not from test results.

### 2026-12-09: follow-ups done (previously out of scope)
- **DORIS VOR and PRARE orbit downloads (snap-engine 32d2a9477d):**
  - Their remote folders had no trailing '/'. DownloadableContentImpl appends the archive name, so it requested `.../Doris/vor2008.zip` and `.../ERS11996.zip` (404) instead of `.../Doris/vor/2008.zip` and `.../ERS1/1996.zip` (200), checked with curl. These orbits never downloaded.
  - Both properties copies are fixed.
  - `DownloadableContentImpl.asFolderURL` adds a missing '/', so old user configurations also work. URLs with a query or a file-like last segment are left alone.
  - `TestSettings` requires every shipped remote folder to end with '/'.
  - The missing `remote_contentVersion.txt` on step.esa.int is server-side: archives are not version-checked, and a local archive is used when present.
- **microwave `NorthArrowComponent` (microwave c1fadcc52):** the image-space angle in radians was passed as a heading in degrees, so the arrow was up to 3.14° off north (0.52° on an image rotated by 30°). The heading is now 0°. NorthArrowComponentTest fails on the old code.
- Tested: sar-io-ephemeris, sar-op-calibration and sar-op-sentinel1, with their dependencies, against the new jar: all pass.

### 2026-12-22: review round 6 (5 reviewers) and its fixes

**Fixed (2 blockers, 4 majors from this branch, 2 older majors)**
- **BLOCKER, `VirtualDirTgz`:** since round 3 a tar with an entry name that is invalid on Windows (`:` in EnMAP time stamps) could not be read at all; the name cleaning was unreachable. Names are cleaned again, and still confined.
- **BLOCKER, mosaics across the antimeridian** lost products silently. Two causes:
  - `computeImageGeoBoundary(Product[])` stored corner longitudes in -180..180 next to a 0..360 boundary.
  - microwave `MosaicOp` asked source geocodings for longitudes beyond 180. This needs the microwave-toolbox branch of the same name (`TestMosaicAntimeridian`).
- **`CommonReaders`:**
  - A COSMO-SkyMed GeoTIFF goes to the COSMO reader only as `x.IMG.tif` with `x.attribs.xml` next to it. Exported `CSK*.tif` files open again through `CommonReaders` (everywhere else only since round 7).
  - `readProduct` throws the chosen reader's error instead of returning null when no other reader accepts the file.
- **`VirtualDirTgz`:** compressed tars in the old V7 format (no "ustar" magic) are read as tars again.
- **`ZipUtils.unzip`:** extracted files get the default permissions on Linux/macOS, not owner-only. Same for the colour palettes in `BaseProductReaderPlugIn`.
- **`DownloadableArchive`:** a damaged orbit/auxcal archive is discarded and downloaded again; it used to block the download forever.
- **`DownloadableContentImpl`:** only a damaged zip is discarded. A local error (disk full, cache not writable) keeps the archive and doesn't download it again.

**Corrections to earlier notes**
- Plain tars starting with "BZh": master fails on them too, so this is not a regression.
- optical-toolbox has its own copies of some classes, but about 30 of its files use the engine's `BaseProductReaderPlugIn`, `VirtualDirEx` or `VirtualDirTgz`: run its tests as well.
- `TestProcessorTest` doesn't cover "a reader per file": all its files are DIMAP.

**Open**
- `FtpDownloader` writes to the final file name and doesn't check the size, so a truncated file can stay.
- `ReaderUtils.addGeoCoding` interpolates corner longitudes through 0 for scenes crossing the antimeridian (as on master).
- `TestUtils.comparePixels` has an absolute tolerance of 1e-4: too wide for S1 GRD sigma0 (~2e-7).
- `StackUtils.getProductTimes` skips a secondary without a time, which shifts the later ones.
- `AbstractMetadataIO` stores 0 for a value it logs as skipped.
- `snap-installer/snap.auxdata.properties` (Docker image) still has the old http URLs and DORIS/PRARE paths.

### 2026-12-22: review round 7 (3 reviewers) and its fixes

**Fixed: defects of round 6**
- **BLOCKER, `VirtualDirTgz`:** a `.gz`/`.bz2` of 512 bytes or more that is not a tar threw an IllegalArgumentException (`TarUtils.verifyCheckSum` throws on ordinary data).
- **`VirtualDirTgz`, Windows:** entries that differ only in invalid characters (`aa:b`, `aa_b`) got each other's content. The later one now gets a number appended. Only invalid characters are replaced, so a folder keeps one name.

**Fixed: older defects of this branch**
- **BLOCKER, `computeImageGeoBoundary(Product[])`:** any extent of 180 degrees or more counted as crossing the antimeridian, so global and wide mosaics collapsed. Crossing is now decided per product, along its border; otherwise the shortest range that holds all products is used. Apart from products closer to each other across 180 degrees, the tested mosaics are bit-identical to master.
- **`ZipUtils.unzip`:** checksums are verified again (`ZipFile` doesn't). Nothing is put in place until the whole archive is good, and several threads or processes can extract the same archive on Windows. `DownloadableContentImpl` verifies the checksum of its entry as well.

**Fixed: also wrong on master** (microwave-toolbox branch of the same name)
- CreateStack with maximum extent lost pixels across the antimeridian. `MosaicOp` and `Collocator` now share the new `SourcePixelLocator`.
- `MosaicOp` with "Weighted Average of Overlap" off gave an empty mosaic (since c322d2d7b). In overlaps the later product is now on top; the order used to change from run to run (`TestMosaicOverlap`).
- The COSMO-SkyMed plug-in claimed every `csk*`/`csg*` GeoTIFF. It now needs the `.attribs.xml` file, in any letter case.

**Decision:** `DownloadableArchive.getContentFiles` logs a damaged download and returns, as on master: the calibrators and orbit readers then try their fallbacks or report the missing file.

**Open**
- `VirtualDirTgz`: an entry named like `T:00/x` (one letter, then a colon) still makes the whole archive unreadable.
- `DownloadableArchive`: if another process replaces a damaged archive at the same moment, the new one can be discarded.

### 2026-12-22: review round 8 (3 reviewers) and its fixes

**Fixed: defects of round 7**
- **`SourcePixelLocator`/`Collocator`:** a geocoding that can't compute pixel positions (e.g. damaged tie points) gave misplaced data; it is an error again.
- **`ZipUtils.unzip`:** its temporary folder could be taken for the orbit file by a parallel job. `PrareOrbitReader` now looks at files only. A failed cleanup no longer hides a damaged archive, and a damaged archive leaves no empty folders.
- **`computeImageGeoBoundary(Product[])`:** a `SceneProperties` used again (mosaic dialog) kept the corners of the earlier products.

**Fixed: also wrong on master**
- `GPF.createProduct(name, parameters, Product...)` passed the products to the operator in hash order.
- microwave `MosaicOp`: a product without the band shifted the products after it.

**Tests:** `TestMosaic.testAllOff` and `testGradientDomain` are enabled again (they need the test data). The CreateStack test checks positions, not only counts. Tests added since round 6 are tagged SNAP-4407. The real-data tests need `-Dtests.data.dir`.

**Open (all on master too)**
- `gpt SAR-Mosaic a b ...` with 10 or more sources: `CommandLineArgs` sorts them as text, so ".10" comes before ".2".
- microwave `MosaicOp`: bands are matched by index instead of name; scaled bands are written raw; above 2^31 pixels the mosaic is cropped instead of made coarser.
- microwave `CosmoSkymedGDALProductDirectory` reads every `.tif` of the folder, so an exported one next to the original makes the original unreadable.
