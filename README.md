## This repo reproduces the slowness of the Spring Boot app startup when the number of components grows

No DB/jms/kafka etc initialization that requires network IO- just pure bean classes with service and rest controllers


### Generate Spring Boot app with large number of Components

Run from the root:

```bash
java scripts/GenerateBenchApp.java --out-java sample-app/target/generated-sources/bench      --out-resources sample-app/target/generated-resources --entities 0 --rest 5000      --mvc 0 --jms 0 --kafka 0 --scheduled 0 --services 5000
```

## Or run the maven plugin to generate the app
```
cd sample-app
mvn clean package -Dbench.entities=0 -Dbench.rest=100 -Dbench.mvc=0
```


### Before/after with a bean type index in `spring-beans` (2026-12-05)

The slowness comes from `DefaultListableBeanFactory.doGetBeanNamesForType`, which checks every bean
definition for each distinct requested type (constructor injection requests each service type once),
so startup grows with *bean definitions × distinct types*. Same apps as above, the same jar with
`BOOT-INF/lib/spring-beans-7.1.0.jar` swapped:

- **7.1.0:** stock jar from Maven Central.
- **type index patch:** `bean-type-index-prefreeze` (indexes frozen and pre-freeze lookups).
- **gh-37768:** [spring-projects/spring-framework#37768](https://github.com/spring-projects/spring-framework/pull/37768)
  (frozen lookups only), with a one-line local NullAway fix so that it compiles.
- **gh-37768 + follow-up:** the PR with sorted-`int[]` index storage (removes +16 MB of retained heap at
  15k beans).

Mean of 2 runs per jar, interleaved per size, `BENCH startup-ms` (JVM uptime at `ApplicationReadyEvent`),
default heap, JDK 27, Apple Silicon (8 cores). Below ~1,000 components, single runs vary by ±0.3 s
(e.g. N=200 REST: the patch ran 1,215 ms and then 1,758 ms), so small-N differences are noise. Raw
data: `results/startup-type-index-2026-12-05.tsv` (git-ignored).

#### N services + N REST controllers (`--mvc 0`)

| N | 7.1.0 (s) | type index patch (s) | gh-37768 (s) | gh-37768 + follow-up (s) | speed-up (patch) |
|---:|---:|---:|---:|---:|---:|
| 2 | 1.083 | 1.034 | 1.052 | 1.060 | 1.0× |
| 10 | 1.071 | 1.019 | 1.048 | 1.022 | 1.1× |
| 20 | 1.129 | 1.047 | 1.063 | 1.067 | 1.1× |
| 50 | 1.145 | 1.081 | 1.090 | 1.093 | 1.1× |
| 100 | 1.173 | 1.171 | 1.131 | 1.129 | 1.0× |
| 200 | 1.266 | 1.486 | 1.360 | 1.298 | 0.9× |
| 500 | 1.582 | 1.481 | 1.540 | 1.558 | 1.1× |
| 1000 | 2.038 | 2.025 | 1.948 | 2.022 | 1.0× |
| 1500 | 2.763 | 2.134 | 2.212 | 2.257 | 1.3× |
| 2000 | 3.856 | 2.486 | 2.591 | 2.556 | 1.6× |
| 3000 | 5.563 | 3.039 | 3.366 | 3.247 | 1.8× |
| 4000 | 9.121 | 3.905 | 4.208 | 4.565 | 2.3× |
| 5000 | 14.918 | 4.748 | 4.665 | 4.838 | 3.1× |

#### N services + N MVC + N REST controllers (`-Pmvc`)

| N | 7.1.0 (s) | type index patch (s) | gh-37768 (s) | gh-37768 + follow-up (s) | speed-up (patch) |
|---:|---:|---:|---:|---:|---:|
| 2 | 1.104 | 1.069 | 1.040 | 1.051 | 1.0× |
| 10 | 1.091 | 1.080 | 1.256 | 1.125 | 1.0× |
| 20 | 1.130 | 1.125 | 1.120 | 1.141 | 1.0× |
| 50 | 1.224 | 1.165 | 1.224 | 1.292 | 1.1× |
| 100 | 1.689 | 1.390 | 1.293 | 1.297 | 1.2× |
| 200 | 1.481 | 1.437 | 1.756 | 1.659 | 1.0× |
| 500 | 2.050 | 1.724 | 1.886 | 1.804 | 1.2× |
| 1000 | 3.237 | 2.362 | 2.531 | 2.530 | 1.4× |
| 1500 | 4.535 | 2.721 | 2.872 | 3.082 | 1.7× |
| 2000 | 6.140 | 3.035 | 3.242 | 3.334 | 2.0× |
| 3000 | 12.836 | 4.300 | 4.269 | 4.274 | 3.0× |
| 4000 | 20.366 | 4.997 | 5.237 | 5.147 | 4.1× |
| 5000 | 28.956 | 5.526 | 6.068 | 6.412 | 5.2× |
| 6000 | 43.675 | 6.655 | 7.117 | 7.232 | 6.6× |

With the index, startup at 6000 + 6000 + 6000 drops from ~44 s to ~7 s (6.6×), and grows roughly
linearly instead of quadratically. The two index implementations are within a few hundred ms of each
other. The patch is slightly ahead at the largest sizes (e.g. 5.5 vs 6.1–6.4 s at x3 N=5000), which
fits its extra pre-freeze coverage, but 2 runs are not enough to measure that difference precisely.



### Generated BenchApp startup times - measured in a separate machine - shows the slowness

Each size has N services and N REST controllers. The numbers are the average of
5 runs (`BENCH startup-ms`, i.e. JVM uptime when the app reaches
`ApplicationReadyEvent`) for `--entities 0 --rest N --mvc 0 --services N`.

| x2 components | Average startup (s) |
|---------------:|--------------------:|
|              2 |          **1.798** |
|             10 |          **1.796** |
|             20 |          **1.903** |
|             50 |          **2.198** |
|            100 |          **2.182** |
|            200 |          **2.582** |
|            500 |          **3.344** |
|           1000 |          **4.502** |
|           1500 |          **5.231** |
|           2000 |          **6.459** |
|           3000 |          **8.350** |
|           4000 |         **11.229** |
|           5000 |         **14.743** |

With N services, N MVC controllers and N REST controllers. (-Pmvc)

| x3 components | Median startup (s) |
|---------------:|-------------------:|
|              2 |          **1.853** |
|             10 |          **1.965** |
|             20 |          **2.238** |
|             50 |          **2.477** |
|            100 |          **2.645** |
|            200 |          **3.167** |
|            500 |          **4.308** |
|           1000 |          **5.940** |
|           1500 |          **7.992** |
|           2000 |         **10.682** |
|           3000 |         **32.377** |
|           4000 |         **27.800** |
|           5000 |         **33.233** |
|           6000 |         **48.537** |