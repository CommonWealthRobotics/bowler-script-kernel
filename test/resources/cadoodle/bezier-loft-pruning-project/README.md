# Frozen Bezier pruning regression

Read-only copies of the 2026-12-05 capture in `temp/bezier-latest-capture`;
`BezierLoftPruningProjectTest` selects `Polished_Submarine_9mYetKjpX1` from the
project and replays it against the saved mesh snapshot in a fresh build directory.
No script downloads or original-project writes are required.

SHA-256:

- `Doodle-218-Profuse_Skyhopper.doodle`: `e84b8b49a14e8af38c08a864a5b13cd7fe08cf3fee3a02dad7c49c0ef8716062`
- `Polished_Submarine_9mYetKjpX1.bez`: `370431fe20f2fd85e33a0bd2ea9004fda0fbeb63859376b77353e29a74860fd8`
- `thumbnail.3mf`: `a0dc9693e7d0cde58edde1b1559b4b13f4f65a43f9185cb7de382607d2fbfc0b`

The saved handles both point along their own contact plane's positive Z normal,
with length half the straight endpoint distance. The regression preserves those
controls and exact endpoint profile vertices while permitting interior pruning.
Outer and hole contours use the same retained station indices. The regression
also measures native intersection volume to verify that the complete hole is
contained in the generated outer loft, including after handle regeneration.
