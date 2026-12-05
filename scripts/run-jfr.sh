#!/usr/bin/env bash
cd "$(dirname "$0")/.."
n=${1:-2000}
out=$(pwd)/results/jfr-$n-$(date +%Y%m%d-%H%M%S)
mkdir -p $out
jfr configure --input $JAVA_HOME/lib/jfr/profile.jfc gc=all allocation-profiling=maximum compiler=all method-profiling=max thread-dump=1s exceptions=all memory-leaks=gc-roots locking-threshold=0ms class-loading=true --output $out/all.jfc
sed -i 's/enabled">false/enabled">true/g' $out/all.jfc
(cd sample-app && mvn -q clean)
java scripts/GenerateBenchApp.java --out-java sample-app/target/generated-sources/bench --out-resources sample-app/target/generated-resources --entities 0 --rest $n --mvc $n --jms 0 --kafka 0 --scheduled 0 --services $n
(cd sample-app && mvn -q package -DskipTests -Dexec.skip=true)
(cd sample-app && java -Dbench.exit=true -XX:StartFlightRecording=filename=$out/startup-$n.jfr,settings=$out/all.jfc,dumponexit=true -XX:FlightRecorderOptions=stackdepth=2048,memorysize=512m -jar target/startup-tests.jar | grep BENCH)
echo $out/startup-$n.jfr
