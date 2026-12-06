# Captured bottom-face loft regression

Extracted from the workspace capture `temp/bezier-bottom-repro`:

- `operation.json`: the last operation of `Doodle-218-Profuse_Skyhopper.doodle`,
  `Jocund_Ranger_8dX0zigbng`, unchanged; deserialize using the CaDoodle Gson adapter
  so the saved internal quaternion convention is preserved.
- `profiles.3mf`: only the two named input mesh objects and their build items from
  `thumbnail.3mf`; original vertices, triangles, transforms and materials retained.
  Unrelated mesh objects/build items removed. No external project is required.
- No `.bez` existed for this operation; the test must initialize fresh controls.

Before the fix the captured operation failed before editor initialization with
`No collection boundary along hole-center direction`. The exact local Z=0 native
slice returned a nonempty, partial contour for `Snazzy_Hovercar_TSDP85ubYb`: one
CCW loop (96 points), missing its hole. `Luminous_Robokitty_4NzMf4q2uu` returned
one CCW loop (67 points) and one CW loop (72 points). The nearly 180-degree bottom
contact rotation grazed the cap; an empty-only fallback could not repair it.
Sampling the nearest boundary's interior within the existing model epsilon
restores one solid and one hole contour on both inputs.
