"""Derive SNAP's 5 arc-minute EGM2008 geoid grid from NGA's 2.5' grid as published by PROJ
(https://cdn.proj.org/us_nga_egm08_25.tif, public domain).

Output egm2008_5min_cm.bin: 2161 rows (90N to 90S) x 4320 columns (180W to 180E - 5'), pixel-is-point,
row-major, big-endian int16 geoid undulation in centimetres. Packed as egm2008_5min_cm.zip.
Usage: python make_egm2008_5min.py <us_nga_egm08_25.tif> <out_dir>
"""
import sys, os, zipfile, hashlib
import numpy as np, tifffile

if len(sys.argv) != 3:
    sys.exit("Usage: python make_egm2008_5min.py <us_nga_egm08_25.tif> <out_dir>")

src, out_dir = sys.argv[1], sys.argv[2]
with tifffile.TiffFile(src) as t:
    page = t.pages[0]
    assert page.shape == (4321, 8640), page.shape
    tiepoint = page.tags["ModelTiepointTag"].value
    assert tiepoint[0:3] == (0.0, 0.0, 0.0), tiepoint
    assert tiepoint[3:5] == (-180.0, 90.0), tiepoint
    scale = page.tags["ModelPixelScaleTag"].value
    assert abs(scale[0] - 2.5 / 60) < 1e-12, scale
    assert abs(scale[1] - 2.5 / 60) < 1e-12, scale
    full = page.asarray().astype(np.float64)

grid = full[::2, ::2]                       # 5' nodes: every second 2.5' node
assert grid.shape == (2161, 4320)
assert np.isfinite(grid).all(), "Non-finite values in EGM2008 grid"
cm = np.rint(grid * 100.0)
assert cm.min() >= -32768 and cm.max() <= 32767
data = cm.astype(">i2").tobytes()

os.makedirs(out_dir, exist_ok=True)
zip_path = os.path.join(out_dir, "egm2008_5min_cm.zip")
info = zipfile.ZipInfo("egm2008_5min_cm.bin", date_time=(1980, 1, 1, 0, 0, 0))
# fixed host OS and permissions so the archive is byte-identical on Windows and Unix
info.create_system = 3
info.external_attr = 0o644 << 16
info.compress_type = zipfile.ZIP_DEFLATED
with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    # a ZipInfo carries its own compression settings, so the level must be given here too
    z.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
print("grid", grid.shape, "min/max m", grid.min(), grid.max())
print("max quantisation error m", float(np.abs(cm / 100.0 - grid).max()))
with open(zip_path, "rb") as f:
    digest = hashlib.sha256(f.read()).hexdigest()
print("zip", zip_path, os.path.getsize(zip_path), "bytes, sha256", digest)
