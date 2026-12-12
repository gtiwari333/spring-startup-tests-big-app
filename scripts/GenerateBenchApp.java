import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Generates the "big app" sources for the startup benchmark.
 *
 * <p>Invoked by {@code sample-app/pom.xml} (exec-maven-plugin) during
 * {@code generate-sources}. Everything is written below {@code target/}, so no
 * generated code is checked in. The generated classes live in
 * {@code com.example.startup.generated} and are picked up by the normal component
 * scan / entity scan / repository scan of the application.
 *
 * <p>Each service is always generated and is the stable boundary: it uses a JPA
 * repository when the matching entity exists, and returns empty values (empty
 * list / empty Optional / log-only) when no entity is available. Controllers and
 * JMS/Kafka listeners depend on the service; the service depends on the
 * repository only when entities are present.
 *
 * <p>{@code --entities 0} is supported: no entity or repository is generated,
 * and services are still emitted for each consumer slot (returning empty
 * values) so the controllers/listeners have something to wire to.
 *
 * <p>{@code --entities N} always generates exactly N entities and, unless
 * {@code --repositories} says otherwise, N repositories, independent of the
 * service count. {@code --repositories R} generates R repositories (0..N);
 * services {@code 1..min(M, N, R)} are backed by the matching repository,
 * services beyond the repository range return empty values. Repositories
 * without a service are still registered as beans. Consumers
 * (controllers/listeners) are distributed over the services round-robin.
 *
 * <p>{@code bench-entities.txt} in the resources output lists the generated
 * entity class names, for harnesses that load them without component scanning.
 *
 * <p>Without {@code --services} (or with {@code --services auto}) the count is derived: one service per entity,
 * or one per consumer slot when there are no entities. Generating only
 * service classes is possible by zeroing all consumers:
 * <pre>
 * java GenerateBenchApp.java --out-java target/generated-sources/bench \
 *     --out-resources target/generated-resources --entities 0 --rest 0 \
 *     --mvc 0 --jms 0 --kafka 0 --scheduled 0 --services 2000
 * </pre>
 * At least one service is required when any consumer is requested.
 *
 * <p>Usage:
 * <pre>
 * java GenerateBenchApp.java --out-java target/generated-sources/bench \
 *     --out-resources target/generated-resources --entities 200 --rest 200 \
 *     --mvc 200  --services 200 --jms 0 --kafka 0 --scheduled 0
 * </pre>
 */
public final class GenerateBenchApp {

	private static final String PACKAGE = "com.example.startup.generated";

	private GenerateBenchApp() {
	}

	public static void main(String[] args) throws IOException {
		Map<String, String> options = parseOptions(args);
		int entities = intOption(options, "--entities", 0);
		int repositories = intOption(options, "--repositories", entities);
		int rest = intOption(options, "--rest", 200);
		int mvc = intOption(options, "--mvc", 200);
		int jms = intOption(options, "--jms", 0);
		int kafka = intOption(options, "--kafka", 0);
		int scheduled = intOption(options, "--scheduled", 0);
		boolean explicitServices = options.containsKey("--services")
				&& !"auto".equals(options.get("--services"));
		int services = explicitServices ? intOption(options, "--services", 0) : 0;
		Path javaOut = Path.of(required(options, "--out-java"));
		Path resourcesOut = Path.of(required(options, "--out-resources"));
		validate(entities, repositories, rest, mvc, jms, kafka, scheduled);
		if (explicitServices && services < 0) {
			throw new IllegalArgumentException("--services must not be negative");
		}

		int serviceCount = explicitServices ? services : computeServiceCount(entities, rest, mvc, jms, kafka);
		if (serviceCount == 0 && (rest + mvc + jms + kafka) > 0) {
			throw new IllegalArgumentException(
					"--services 0 is not allowed when controllers/listeners are requested");
		}

		reset(javaOut, "target/generated-sources/bench");
		reset(resourcesOut, "target/generated-resources");

		Path javaRoot = javaOut.resolve(PACKAGE.replace('.', '/'));
		Path templatesRoot = resourcesOut.resolve("templates/generated");
		Files.createDirectories(templatesRoot);

		// Entities are always emitted; repositories only up to --repositories.
		for (int i = 1; i <= entities; i++) {
			String n = number(i);
			write(javaRoot.resolve("entity/BenchEntity" + n + ".java"), entity(n));
			if (i <= repositories) {
				write(javaRoot.resolve("repository/BenchEntity" + n + "Repository.java"), repository(n));
			}
		}
		// Services with a repository use it; the others use the empty-value service.
		for (int i = 1; i <= serviceCount; i++) {
			String n = number(i);
			write(javaRoot.resolve("service/BenchEntity" + n + "Service.java"),
					repositoryBacked(i, entities, repositories) ? service(n) : serviceWithoutEntity(n));
		}
		for (int i = 1; i <= rest; i++) {
			String n = number(i);
			int svc = serviceIndex(i, serviceCount);
			boolean entityBacked = repositoryBacked(svc, entities, repositories);
			write(javaRoot.resolve("rest/BenchRest" + n + "Controller.java"), restController(n, svc, entityBacked));
		}
		for (int i = 1; i <= mvc; i++) {
			String n = number(i);
			int svc = serviceIndex(i, serviceCount);
			boolean entityBacked = repositoryBacked(svc, entities, repositories);
			write(javaRoot.resolve("mvc/BenchMvc" + n + "Controller.java"), mvcController(n, svc, entityBacked));
			write(templatesRoot.resolve("mvc-" + n + ".html"), template(n));
		}
		for (int i = 1; i <= jms; i++) {
			String n = number(i);
			int svc = serviceIndex(i, serviceCount);
			boolean entityBacked = repositoryBacked(svc, entities, repositories);
			write(javaRoot.resolve("jms/BenchJms" + n + "Listener.java"), jmsListener(n, svc, entityBacked));
		}
		for (int i = 1; i <= kafka; i++) {
			String n = number(i);
			int svc = serviceIndex(i, serviceCount);
			boolean entityBacked = repositoryBacked(svc, entities, repositories);
			write(javaRoot.resolve("kafka/BenchKafka" + n + "Listener.java"), kafkaListener(n, svc, entityBacked));
		}
		for (int i = 1; i <= scheduled; i++) {
			String n = number(i);
			write(javaRoot.resolve("scheduled/BenchScheduled" + n + "Task.java"), scheduledTask(n));
		}
		if (scheduled > 0) {
			write(javaRoot.resolve("BenchSchedulingConfiguration.java"), schedulingConfiguration());
		}

		write(resourcesOut.resolve("bench-app.properties"),
				properties(entities, repositories, serviceCount, rest, mvc, jms, kafka, scheduled));
		write(resourcesOut.resolve("bench-entities.txt"), entityClassNames(entities));
		System.out.printf("Generated big app: %d entities, %d repositories, %d services, "
						+ "%d REST controllers, %d MVC controllers, %d JMS listeners, %d Kafka listeners, "
						+ "%d scheduled tasks%n",
				entities, repositories, serviceCount, rest, mvc, jms, kafka, scheduled);
	}

	/**
	 * Whether the service at {@code index} has an entity and a repository to use.
	 */
	private static boolean repositoryBacked(int index, int entities, int repositories) {
		return index <= entities && index <= repositories;
	}

	/**
	 * Number of service slots to emit. When entities exist, services are 1:1
	 * with entities (existing behaviour). When no entities exist, one service is
	 * emitted per consumer slot so controllers/listeners have something to wire
	 * to.
	 */
	private static int computeServiceCount(int entities, int rest, int mvc, int jms, int kafka) {
		if (entities > 0) {
			return entities;
		}
		return Math.max(Math.max(rest, mvc), Math.max(jms, kafka));
	}

	/**
	 * Returns the index of the service that the consumer at {@code index}
	 * should use: a round-robin mapping into {@code 1..services}.
	 */
	private static int serviceIndex(int index, int services) {
		return ((index - 1) % services) + 1;
	}

	private static String number(int index) {
		return String.format("%04d", index);
	}

	private static void validate(int entities, int repositories, int rest, int mvc, int jms, int kafka,
								 int scheduled) {
		int[] counts = { entities, repositories, rest, mvc, jms, kafka, scheduled };
		String[] names = { "entities", "repositories", "rest", "mvc", "jms", "kafka", "scheduled" };
		for (int i = 0; i < counts.length; i++) {
			if (counts[i] < 0) {
				throw new IllegalArgumentException("--" + names[i] + " must not be negative");
			}
		}
		if (repositories > entities) {
			throw new IllegalArgumentException("--repositories must not exceed --entities");
		}
		// NOTE: --entities 0 is allowed. Controllers/listeners are wired to
		// services that return empty values instead of to a repository.
	}

	private static Map<String, String> parseOptions(String[] args) {
		Map<String, String> options = new HashMap<>();
		for (int i = 0; i < args.length; i++) {
			if (!args[i].startsWith("--") || i + 1 >= args.length) {
				throw new IllegalArgumentException("Expected --name value, got: " + args[i]);
			}
			options.put(args[i], args[++i]);
		}
		return options;
	}

	private static String required(Map<String, String> options, String name) {
		String value = options.get(name);
		if (value == null) {
			throw new IllegalArgumentException("Missing required option " + name);
		}
		return value;
	}

	private static int intOption(Map<String, String> options, String name, int defaultValue) {
		String value = options.get(name);
		return (value != null) ? Integer.parseInt(value) : defaultValue;
	}

	/**
	 * Remove a previously generated directory. The suffix check makes sure a bad
	 * command line cannot delete an arbitrary directory.
	 */
	private static void reset(Path dir, String expectedSuffix) throws IOException {
		if (Files.exists(dir)) {
			String path = dir.toAbsolutePath().normalize().toString().replace('\\', '/');
			if (!path.endsWith(expectedSuffix)) {
				throw new IllegalStateException(
						"Refusing to clean " + dir + ": path does not end with " + expectedSuffix);
			}
			try (Stream<Path> paths = Files.walk(dir)) {
				paths.sorted(Comparator.reverseOrder()).forEach((pathToDelete) -> {
					try {
						Files.delete(pathToDelete);
					}
					catch (IOException ex) {
						throw new UncheckedIOException(ex);
					}
				});
			}
		}
		Files.createDirectories(dir);
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

	private static String properties(int entities, int repositories, int services, int rest, int mvc, int jms,
									 int kafka, int scheduled) {
		StringBuilder properties = new StringBuilder();
		properties.append("bench.summary=entities=").append(entities)
				.append(",repositories=").append(repositories)
				.append(",services=").append(services)
				.append(",restControllers=").append(rest)
				.append(",mvcControllers=").append(mvc)
				.append(",jmsListeners=").append(jms)
				.append(",kafkaListeners=").append(kafka)
				.append(",scheduledTasks=").append(scheduled)
				.append('\n');
		if (jms > 0) {
			properties.append("spring.artemis.embedded.queues=");
			for (int i = 1; i <= jms; i++) {
				if (i > 1) {
					properties.append(',');
				}
				properties.append("bench.jms.queue.").append(number(i));
			}
			properties.append('\n');
		}
		return properties.toString();
	}

	/**
	 * One generated entity class name per line; empty when no entities exist.
	 */
	private static String entityClassNames(int entities) {
		StringBuilder names = new StringBuilder();
		for (int i = 1; i <= entities; i++) {
			names.append(PACKAGE).append(".entity.BenchEntity").append(number(i)).append('\n');
		}
		return names.toString();
	}

	private static String entity(String n) {
		return """
				package com.example.startup.generated.entity;

				import java.time.Instant;

				import jakarta.persistence.Entity;
				import jakarta.persistence.GeneratedValue;
				import jakarta.persistence.GenerationType;
				import jakarta.persistence.Id;
				import jakarta.persistence.Table;

				@Entity
				@Table(name = "bench_entity_%1$s")
				public class BenchEntity%1$s {

					@Id
					@GeneratedValue(strategy = GenerationType.IDENTITY)
					private Long id;

					private String name;

					private String description;

					private int quantity;

					private Instant createdAt = Instant.now();

					public Long getId() {
						return this.id;
					}

					public void setId(Long id) {
						this.id = id;
					}

					public String getName() {
						return this.name;
					}

					public void setName(String name) {
						this.name = name;
					}

					public String getDescription() {
						return this.description;
					}

					public void setDescription(String description) {
						this.description = description;
					}

					public int getQuantity() {
						return this.quantity;
					}

					public void setQuantity(int quantity) {
						this.quantity = quantity;
					}

					public Instant getCreatedAt() {
						return this.createdAt;
					}

					public void setCreatedAt(Instant createdAt) {
						this.createdAt = createdAt;
					}

				}
				""".formatted(n);
	}

	private static String repository(String n) {
		return """
				package com.example.startup.generated.repository;

				import java.util.List;

				import com.example.startup.generated.entity.BenchEntity%1$s;
				import org.springframework.data.jpa.repository.JpaRepository;

				public interface BenchEntity%1$sRepository extends JpaRepository<BenchEntity%1$s, Long> {

					List<BenchEntity%1$s> findByName(String name);

					List<BenchEntity%1$s> findByQuantityGreaterThan(int quantity);

					boolean existsByName(String name);

				}
				""".formatted(n);
	}

	/**
	 * Service backed by a JPA repository (emitted when an entity exists).
	 */
	private static String service(String n) {
		return """
				package com.example.startup.generated.service;

				import java.util.List;
				import java.util.Optional;

				import com.example.startup.generated.entity.BenchEntity%1$s;
				import com.example.startup.generated.repository.BenchEntity%1$sRepository;
				import org.slf4j.Logger;
				import org.slf4j.LoggerFactory;
				import org.springframework.stereotype.Service;

				@Service
				public class BenchEntity%1$sService {

					private static final Logger log = LoggerFactory.getLogger(BenchEntity%1$sService.class);

					private final BenchEntity%1$sRepository repository;

					public BenchEntity%1$sService(BenchEntity%1$sRepository repository) {
						this.repository = repository;
					}

					public List<BenchEntity%1$s> findAll() {
						log.info("BenchEntity%1$s: findAll");
						return this.repository.findAll();
					}

					public Optional<BenchEntity%1$s> findById(Long id) {
						log.info("BenchEntity%1$s: findById {}", id);
						return this.repository.findById(id);
					}

					public void handleMessage(String value) {
						boolean exists = this.repository.existsByName(value);
						log.info("BenchEntity%1$s: value='{}' existsInDb={}", value, exists);
					}

				}
				""".formatted(n);
	}

	/**
	 * Service used when no entity exists for this slot (services beyond the
	 * entity range). Returns empty values so the controllers/listeners
	 * still have something to inject and call.
	 */
	private static String serviceWithoutEntity(String n) {
		return """
				package com.example.startup.generated.service;

				import java.util.Collections;
				import java.util.List;
				import java.util.Optional;

				import org.slf4j.Logger;
				import org.slf4j.LoggerFactory;
				import org.springframework.stereotype.Service;

				@Service
				public class BenchEntity%1$sService {

					private static final Logger log = LoggerFactory.getLogger(BenchEntity%1$sService.class);

					public List<Object> findAll() {
						log.info("BenchEntity%1$s: findAll (no entities configured)");
						return Collections.emptyList();
					}

					public Optional<Object> findById(Long id) {
						log.info("BenchEntity%1$s: findById {} (no entities configured)", id);
						return Optional.empty();
					}

					public void handleMessage(String value) {
						log.info("BenchEntity%1$s: value='{}' (no entities configured)", value);
					}

				}
				""".formatted(n);
	}

	private static String restController(String n, int serviceIndex, boolean entityBacked) {
		if (!entityBacked) {
			return restControllerEmpty(n, number(serviceIndex));
		}
		String s = number(serviceIndex);
		return """
				package com.example.startup.generated.rest;

				import java.util.List;

				import com.example.startup.generated.entity.BenchEntity%2$s;
				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.http.ResponseEntity;
				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.PathVariable;
				import org.springframework.web.bind.annotation.RequestMapping;
				import org.springframework.web.bind.annotation.RestController;

				@RestController
				@RequestMapping("/api/bench-%1$s")
				public class BenchRest%1$sController {

					private final BenchEntity%2$sService service;

					public BenchRest%1$sController(BenchEntity%2$sService service) {
						this.service = service;
					}

					@GetMapping
					public List<BenchEntity%2$s> list() {
						return this.service.findAll();
					}

					@GetMapping("/{id}")
					public ResponseEntity<BenchEntity%2$s> get(@PathVariable Long id) {
						return this.service.findById(id).map(ResponseEntity::ok)
								.orElseGet(() -> ResponseEntity.notFound().build());
					}

				}
				""".formatted(n, s);
	}

	/**
	 * REST controller backed by the empty-value service (emitted when
	 * {@code --entities 0}). The service is the boundary; it returns empty
	 * results so the controller compiles unchanged.
	 */
	private static String restControllerEmpty(String n, String s) {
		return """
				package com.example.startup.generated.rest;

				import java.util.List;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.http.ResponseEntity;
				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.PathVariable;
				import org.springframework.web.bind.annotation.RequestMapping;
				import org.springframework.web.bind.annotation.RestController;

				@RestController
				@RequestMapping("/api/bench-%1$s")
				public class BenchRest%1$sController {

					private final BenchEntity%2$sService service;

					public BenchRest%1$sController(BenchEntity%2$sService service) {
						this.service = service;
					}

					@GetMapping
					public List<Object> list() {
						return this.service.findAll();
					}

					@GetMapping("/{id}")
					public ResponseEntity<Object> get(@PathVariable Long id) {
						return this.service.findById(id).map(ResponseEntity::ok)
								.orElseGet(() -> ResponseEntity.notFound().build());
					}

				}
				""".formatted(n, s);
	}

	private static String mvcController(String n, int serviceIndex, boolean entityBacked) {
		if (!entityBacked) {
			return mvcControllerEmpty(n, number(serviceIndex));
		}
		String s = number(serviceIndex);
		return """
				package com.example.startup.generated.mvc;

				import com.example.startup.generated.entity.BenchEntity%2$s;
				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.stereotype.Controller;
				import org.springframework.ui.Model;
				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.RequestMapping;
				import org.springframework.web.bind.annotation.RequestParam;

				@Controller
				@RequestMapping("/mvc/bench-%1$s")
				public class BenchMvc%1$sController {

					private final BenchEntity%2$sService service;

					public BenchMvc%1$sController(BenchEntity%2$sService service) {
						this.service = service;
					}

					@GetMapping
					public String list(@RequestParam(defaultValue = "bench") String name, Model model) {
						this.service.handleMessage(name);
						model.addAttribute("entityName", "BenchEntity%2$s");
						model.addAttribute("items", this.service.findAll());
						return "generated/mvc-%1$s";
					}

				}
				""".formatted(n, s);
	}

	private static String mvcControllerEmpty(String n, String s) {
		return """
				package com.example.startup.generated.mvc;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.stereotype.Controller;
				import org.springframework.ui.Model;
				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.RequestMapping;
				import org.springframework.web.bind.annotation.RequestParam;

				@Controller
				@RequestMapping("/mvc/bench-%1$s")
				public class BenchMvc%1$sController {

					private final BenchEntity%2$sService service;

					public BenchMvc%1$sController(BenchEntity%2$sService service) {
						this.service = service;
					}

					@GetMapping
					public String list(@RequestParam(defaultValue = "bench") String name, Model model) {
						this.service.handleMessage(name);
						model.addAttribute("entityName", "none");
						model.addAttribute("items", this.service.findAll());
						return "generated/mvc-%1$s";
					}

				}
				""".formatted(n, s);
	}

	private static String jmsListener(String n, int serviceIndex, boolean entityBacked) {
		if (!entityBacked) {
			return jmsListenerEmpty(n, number(serviceIndex));
		}
		String s = number(serviceIndex);
		return """
				package com.example.startup.generated.jms;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.jms.annotation.JmsListener;
				import org.springframework.stereotype.Component;

				@Component
				public class BenchJms%1$sListener {

					private final BenchEntity%2$sService service;

					public BenchJms%1$sListener(BenchEntity%2$sService service) {
						this.service = service;
					}

					@JmsListener(destination = "bench.jms.queue.%1$s")
					public void onMessage(String message) {
						this.service.handleMessage(message);
					}

				}
				""".formatted(n, s);
	}

	private static String jmsListenerEmpty(String n, String s) {
		return """
				package com.example.startup.generated.jms;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.jms.annotation.JmsListener;
				import org.springframework.stereotype.Component;

				@Component
				public class BenchJms%1$sListener {

					private final BenchEntity%2$sService service;

					public BenchJms%1$sListener(BenchEntity%2$sService service) {
						this.service = service;
					}

					@JmsListener(destination = "bench.jms.queue.%1$s")
					public void onMessage(String message) {
						this.service.handleMessage(message);
					}

				}
				""".formatted(n, s);
	}

	private static String kafkaListener(String n, int serviceIndex, boolean entityBacked) {
		if (!entityBacked) {
			return kafkaListenerEmpty(n, number(serviceIndex));
		}
		String s = number(serviceIndex);
		return """
				package com.example.startup.generated.kafka;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.kafka.annotation.KafkaListener;
				import org.springframework.stereotype.Component;

				@Component
				public class BenchKafka%1$sListener {

					private final BenchEntity%2$sService service;

					public BenchKafka%1$sListener(BenchEntity%2$sService service) {
						this.service = service;
					}

					@KafkaListener(topics = "bench.kafka.topic.%1$s", groupId = "bench-kafka-group-%1$s")
					public void onMessage(String message) {
						this.service.handleMessage(message);
					}

				}
				""".formatted(n, s);
	}

	private static String kafkaListenerEmpty(String n, String s) {
		return """
				package com.example.startup.generated.kafka;

				import com.example.startup.generated.service.BenchEntity%2$sService;
				import org.springframework.kafka.annotation.KafkaListener;
				import org.springframework.stereotype.Component;

				@Component
				public class BenchKafka%1$sListener {

					private final BenchEntity%2$sService service;

					public BenchKafka%1$sListener(BenchEntity%2$sService service) {
						this.service = service;
					}

					@KafkaListener(topics = "bench.kafka.topic.%1$s", groupId = "bench-kafka-group-%1$s")
					public void onMessage(String message) {
						this.service.handleMessage(message);
					}

				}
				""".formatted(n, s);
	}

	private static String scheduledTask(String n) {
		return """
				package com.example.startup.generated.scheduled;

				import org.springframework.scheduling.annotation.Scheduled;
				import org.springframework.stereotype.Component;

				@Component
				public class BenchScheduled%1$sTask {

					@Scheduled(fixedDelay = 3600000, initialDelay = 3600000)
					public void run() {
						// no-op: registered at startup, first execution an hour later
					}

				}
				""".formatted(n);
	}

	private static String schedulingConfiguration() {
		return """
				package com.example.startup.generated;

				import org.springframework.context.annotation.Configuration;
				import org.springframework.scheduling.annotation.EnableScheduling;

				@Configuration(proxyBeanMethods = false)
				@EnableScheduling
				public class BenchSchedulingConfiguration {

				}
				""";
	}

	private static String template(String n) {
		return """
				<!DOCTYPE html>
				<html lang="en" xmlns:th="http://www.thymeleaf.org">
				<head>
				  <meta charset="UTF-8">
				  <title>Bench MVC %1$s</title>
				</head>
				<body>
				  <h1>Bench MVC %1$s</h1>
				  <p th:if="${#lists.isEmpty(items)}">No rows</p>
				  <ul>
				    <li th:each="item : ${items}" th:text="${item.name}">item</li>
				  </ul>
				</body>
				</html>
				""".formatted(n);
	}

}
