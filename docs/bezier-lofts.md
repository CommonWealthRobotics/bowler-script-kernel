# Bezier lofts

## Existing editor

`com.neuronrobotics.bowlerkernel.Bezier3d.BezierEditor` remains the editable object.
It retains the four control handles, shared endpoints between linked curves,
control lines, and JSON backing file. Configure two polygon profiles to enable
loft geometry:

```java
BezierEditor editor = new BezierEditor(new File("curve.json"), 12);
editor.setStart(0, 0, 0);
editor.setEnd(40, 20, 90);
editor.setCP1(0, 0, 30);
editor.setCP2(30, 10, 60);
editor.setProfiles(firstPolygon, secondPolygon);
editor.setDisplayThickness(0.1);

editor.awaitGeometry();
CSG solid = editor.getLoft();
editor.awaitSaves();
```

Use the application's JavaFX lifecycle when constructing or displaying the editor.
A saved section count takes precedence over the constructor's fallback count;
`setSectionCount(count)` changes it explicitly. The count includes both endpoints,
so 12 sections produce 11 section-to-section lofts.

### Display and manufacturing geometry

- `getCSG()` returns control handles and thin section previews.
- `get()` also returns the control lines.
- `getLoft()` / `toCSG()` returns the separate manufacturing solid.
- `getArcLength()` reports the prepared curve length.
- Preview sections retain their non-manufacturing `skeleton` metadata. That
  metadata is not applied to the final solid.

Dragging requests preparation on a background worker. Pending and invalid previews
are hidden, and obsolete computations cannot replace newer geometry. Existing CSG,
MeshView and Affine identities are retained when the section count is unchanged.
When the count changes, new preview objects replace the list.

Register `addRefreshListener(...)` to update a renderer or status display when
prepared geometry changes. The callback runs on the JavaFX thread. A renderer
that owns the displayed object list should refresh that list after a count change.
Run expensive final-solid generation on a script/background thread rather than in
an interactive drag callback.

`GeometryState` distinguishes `UNCONFIGURED`, `PENDING`, `READY` and `INVALID`.
`awaitGeometry()` waits for the observed preparation task, not for subsequent
edits or JavaFX rendering. In `INVALID`, `getGeometryFailure()` exposes the cause.
`READY` means the section geometry is prepared; final assembly can still reject a
tight bend or an intersecting side mesh. `getLoft()` rejects pending/invalid data
and detects a curve change during final generation instead of returning a stale
solid.

With no profiles configured, the existing marker display and legacy transform
convention remain available.

## Geometry pipeline

The headless geometry entry point is `eu.mihosoft.vrl.v3d.loft.BezierLoft`:

```java
BezierLoft prepared = BezierLoft.prepare(firstPolygon, secondPolygon,
    start, control1, control2, end, 12, 0.1);
CSG straightTemplate = prepared.getStraightLoft();
CSG finalSolid = prepared.toCSG();
```

1. Validate and rigidly flatten each profile into XY, then independently center
   its bounding box at the origin. Winding reversal does not mirror the outline.
2. Compute cubic Bezier arc length by adaptive integration of the analytic 3D
   speed. Control-polygon length is not used as the curve length.
3. Move the second normalized profile to Z equal to the arc length and construct
   one straight `Loft`. Its height bands align with the requested stations.
4. Obtain internal station contours through strict native `Slice.atHeight`.
   The exact endpoint profiles supply the limiting first and last sections.
   Slice XY offsets are retained; individual intermediate sections are not
   recentered.
5. Invert the arc-length map to place stations at equal physical path intervals.
   Rotation-minimizing transport frames put each local +Z axis along the tangent.
6. Use ordinary `Loft.Mode.OPTIMIZED` between consecutive world-space sections.
   This keeps their shared boundary vertex sets consistent. Remove internal caps,
   retain the two end caps, and assemble with shared EXACT CSG indexing.
7. Check oriented edge closure and global face intersections, then obtain volume
   and surface area from Manifold.

Local previews are thin closed extrusions built with `Extrude.monotoneExtrude`
and the common cap triangulator. Their default thickness is 0.1 model units.
They are centered on local Z=0 and placed using the same station frames as the
final geometry.

Prepared getters return defensive copies for the template, local/world sections,
frames and preview solids. `toCSG()` caches a successful assembly internally and
returns a copy.

## Persistence

Existing coordinate keys remain under the `bezier` object. Added data uses the
same numeric-array convention:

| Key | Contents |
| --- | --- |
| `start point`, `control one`, `control two`, `end point` | Original XYZ control coordinates |
| `number of points` | One integer-valued section count |
| `profile first`, `profile second` | Flattened XYZ triples for the original profile vertices |
| `display thickness` | One positive thickness exceeding model resolution |

Profiles are saved before normalization, so loading preserves the caller's source
coordinates. Arc length, slices and meshes are derived again instead of being
persisted. Unknown JSON fields are retained. Malformed documents fail without
being overwritten; constructing an editor does not automatically rewrite its
file.

Saves use immutable snapshots and a serial writer, so later handle edits are not
dropped behind an earlier write. `awaitSaves()` waits for the observed queued save
and reports failures. The URL constructor retains the existing repository-backed
save behavior; local-file tests never invoke it.

## Limits

Profiles must be finite, simple planar polygons. Multiple slice contours or holes
are rejected. Zero-length paths, interior stationary points/cusps, and undefined
transport frames fail explicitly. Antiparallel consecutive station tangents can
require more sections. The frames use discrete parallel transport between
stations, rather than continuous-frame differential-equation integration.

A curve can bend too tightly for its profile width or selected station count.
Those cases fail the existing loft plane-separation or global intersection checks
instead of being replaced by convex hulls or repaired substitute geometry.

Linked editors retain shared handles and tangent-control linkage. Each curve
starts its own transport frame; matching in-plane roll between separate curved
solids is not an additional cross-editor constraint.

## L-to-oval inspection test

`BezierLoftTest.lShapeToOvalAlongSpatialBezier` reads `l6.svg` and `oval20.svg`,
uses 12 sections, and follows these cubic controls:

```text
start:    (0, 0, 0)
control1: (0, 0, 30)
control2: (30, 10, 60)
end:      (40, 20, 90)
```

All inspection files are together in `JCSG/loft-test-cases/results/BezierLoftTest/`:

- `lShapeToOvalAlongSpatialBezier--straight-template.3mf`
- `lShapeToOvalAlongSpatialBezier--curved-loft.3mf`
- `lShapeToOvalAlongSpatialBezier--section-00.3mf` through `section-11.3mf`

Run from the application repository root:

```sh
./gradlew :BowlerStudio:libraries:bowler-script-kernel:JCSG:test \
  --tests '*BezierLoftTest.lShapeToOvalAlongSpatialBezier'
```

The test checks station count and endpoint placement, thin preview dimensions,
finite positive Manifold measurements, closed oriented edges, and face
intersections. SVG sources remain editable inputs; generated 3MFs are ignored.

Kernel `BezierEditorTest` exercises the actual JavaFX handles, preview updates and
local-file saving. It requires a working display (or a virtual X server on Linux).
It can use `JAVA_TOOL_OPTIONS=-Dprism.order=sw` to test node and mesh-data behavior
without a GPU pipeline. Persistence-only and JCSG geometry tests do not require a
JavaFX display.
