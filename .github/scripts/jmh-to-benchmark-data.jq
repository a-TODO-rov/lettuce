# Converts JMH's JSON results (-rf json) into github-action-benchmark's custom format.
# Names, values, units and the iterations/forks/threads text match the action's own 'jmh' mode,
# so existing charts continue. For CommandPathBenchmark, the bytes allocated per operation
# (JMH -prof gc) are added to 'extra', which the benchmarks page shows when hovering a point.
[ .[] | {
    name: (.benchmark + (if (.params // {}) == {} then "" else " ( " + (.params | tojson) + " )" end)),
    value: .primaryMetric.score,
    unit: .primaryMetric.scoreUnit,
    extra: ("iterations: \(.measurementIterations)\nforks: \(.forks)\nthreads: \(.threads)"
        + (if (.benchmark | contains("CommandPathBenchmark")) then
             ([ (.secondaryMetrics // {}) | to_entries[] | select(.key | endswith("gc.alloc.rate.norm")) | .value.score ] as $bytes
              | if ($bytes | length) > 0 then "\nallocated: \($bytes[0] | round) B/op" else "" end)
           else "" end))
  } ]
