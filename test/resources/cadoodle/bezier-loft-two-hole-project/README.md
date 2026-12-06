# Frozen contact-slice regression

Copied from `temp/two-hole-loft-repro` without modifying the original project.
`profiles.3mf` is the frozen `thumbnail.3mf`; the two operation JSON files are
extracted unchanged from the final two saved operations, and each `.bez` is the
corresponding saved curve.

- First source: `Supersonic_Starship_Su4OSh61qF`.
- Second source: `Prolific_Sprite_JMZ8c08u4d`.
- Operations: `Starry_Colossus_suvMwVYyGo`, `Polished_Skiff_TrBD5yva8w`.
- Deserialize operations through `CaDoodleJsonOperationAdapterFactory`; internal
  serialized RotationNR quaternion signs are not constructor arguments.
- Despite the reproduction folder's “two-hole” label, each recorded contact
  slice contains two loops: one outer boundary and one connected hole. Both
  operations must therefore add one solid and one hole.

The original failure is in straight-template preparation, not final bent-mesh
assembly. The first hole's valid 1.5e-8 edge maps to roughly 2.5e-9 on the smaller
perimeter. All 16 arc-length phases reject that new interval at EPSILON=1e-8.
Resolution-aware parameter intervals retain every original corner while keeping
new correspondence samples representable; search budgets and geometry
validation remain unchanged.
