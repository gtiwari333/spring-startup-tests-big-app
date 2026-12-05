package com.example.startup;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.Properties;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sample app
 * <p>
 * On {@link ApplicationReadyEvent} it prints {@code BENCH startup-ms=<jvm uptime>} and
 * exits when {@code -Dbench.exit=true}, so that a JFR recording is dumped on exit.
 */
@SpringBootApplication
public class StartupApp {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(StartupApp.class);
        application.addListeners(new BenchListener());
        application.run(args);
    }

    @RestController
    static class GreetingController {

        @GetMapping("/")
        Map<String, String> greetings() {
            return Map.of("hello", "world");
        }

    }

    static class BenchListener implements ApplicationListener<ApplicationReadyEvent> {

        private static final String APP_SUMMARY = loadAppSummary();

        @Override
        public void onApplicationEvent(ApplicationReadyEvent event) {
            long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
            Runtime runtime = Runtime.getRuntime();
            long heapUsed = runtime.totalMemory() - runtime.freeMemory();
            long heapCommitted = runtime.totalMemory();
            int threads = ManagementFactory.getThreadMXBean().getThreadCount();
            // CPU time is far less sensitive than wall-clock time to other load on the machine;
            // the listener runs on the main thread, which does nearly all of the startup work.
            long mainCpuMs = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime() / 1_000_000;
            long processCpuMs = (ManagementFactory
                    .getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)
                    ? os.getProcessCpuTime() / 1_000_000 : -1;
            System.out.println("BENCH startup-ms=" + uptime + " spring-ms=" + event.getTimeTaken().toMillis()
                    + " classes=" + ManagementFactory.getClassLoadingMXBean().getTotalLoadedClassCount()
                    + " heap-used-mb=" + heapUsed / (1024 * 1024)
                    + " heap-committed-mb=" + heapCommitted / (1024 * 1024) + " threads=" + threads
                    + " main-cpu-ms=" + mainCpuMs + " cpu-ms=" + processCpuMs + APP_SUMMARY);
            if (Boolean.getBoolean("bench.exit")) {
                System.exit(SpringApplication.exit(event.getApplicationContext()));
            }
        }

        /**
         * Reads the counts written by tools/GenerateBenchApp.java, if this is the big app.
         */
        private static String loadAppSummary() {
            try (InputStream in = StartupApp.class.getResourceAsStream("/bench-app.properties")) {
                if (in == null) {
                    return "";
                }
                Properties properties = new Properties();
                properties.load(in);
                String summary = properties.getProperty("bench.summary");
                return (summary != null) ? " app=" + summary : "";
            } catch (IOException ex) {
                return "";
            }
        }

    }

}
