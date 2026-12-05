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

### Generated BenchApp startup times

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