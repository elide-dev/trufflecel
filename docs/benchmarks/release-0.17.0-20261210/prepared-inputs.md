# Caller-prepared input controls

Same four full 69-binding inputs and captured-array lookup; preparation excluded.

| Runtime | Fixture | Planner | Ordinary map ns/op | Immutable map ns/op | Ordinary B/op | Immutable B/op |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| jvm | scalar-wide | default | 542.40 | 25.38 | 2,936.00 | 72.00 |
| jvm | scalar-wide | optimized | 537.42 | 25.80 | 2,936.00 | 72.00 |
| jvm | proto-policy | default | 1,233.77 | 683.27 | 4,142.00 | 1,294.00 |
| jvm | proto-policy | optimized | 1,157.51 | 620.10 | 4,046.00 | 1,182.00 |
| svm | scalar-wide | default | 1,347.00 | 64.10 | 3,504.00 | 120.00 |
| svm | scalar-wide | optimized | 1,358.47 | 63.86 | 3,504.00 | 120.00 |
| svm | proto-policy | default | 2,477.46 | 1,157.50 | 4,794.00 | 1,410.00 |
| svm | proto-policy | optimized | 2,268.21 | 997.95 | 4,598.00 | 1,214.00 |
