package com.mudlej.mjgallery.architecture;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

public abstract class ProjectDependencyArchitectureTask extends DefaultTask {
    private static final String SEPARATOR = "\u001f";
    private static final Set<String> CAPABILITY_PROJECTS = Set.of(
            ":preferences", ":diagnostics", ":library", ":media");
    private static final Set<String> EXPECTED_PROJECTS = Set.of(
            ":",
            ":feature",
            ":benchmark",
            ":app",
            ":domain",
            ":preferences",
            ":diagnostics",
            ":library",
            ":media",
            ":design",
            ":feature:browse",
            ":feature:viewer",
            ":feature:memories",
            ":feature:editor",
            ":feature:settings");
    private static final Set<String> SELF_TEST_DECLARATION_CONFIGURATIONS = Set.of(
            "debugAndroidTestCompileClasspath",
            "debugAndroidTestRuntimeClasspath",
            "debugUnitTestCompileClasspath",
            "debugUnitTestRuntimeClasspath",
            "releaseAndroidTestCompileClasspath",
            "releaseAndroidTestRuntimeClasspath",
            "releaseUnitTestCompileClasspath",
            "releaseUnitTestRuntimeClasspath");
    private static final Set<String> MANDATORY_LIFECYCLE_TASKS = Set.of(
            ":app:assembleDebug",
            ":app:assembleRelease",
            ":benchmark:assembleBenchmark",
            ":feature:browse:connectedDebugAndroidTest",
            ":media:connectedDebugAndroidTest",
            ":media:testDebugUnitTest");
    private static final Set<String> RELEASE_TEST_LIFECYCLE_TASKS = Set.of(
            ":app:assembleReleaseAndroidTest",
            ":app:connectedReleaseAndroidTest");

    @Input
    public abstract ListProperty<String> getDeclarations();

    @Input
    public abstract ListProperty<String> getConfigurationInheritance();

    @Input
    public abstract ListProperty<String> getConfigurationNames();

    @Input
    public abstract ListProperty<String> getAppProductionConfigurations();

    @Input
    public abstract ListProperty<String> getProjectNames();

    @Input
    public abstract ListProperty<String> getRequiredLifecycleTasks();

    @Input
    public abstract ListProperty<String> getWiredLifecycleTasks();

    @Input
    public abstract Property<Boolean> getRunNegativeControls();

    @TaskAction
    public void verifyArchitecture() {
        Inputs inputs = inputs();
        verify(inputs);
        if (getRunNegativeControls().get()) {
            verifyNegativeControls(inputs);
            getLogger().lifecycle("Project dependency architecture negative controls passed.");
        } else {
            getLogger().lifecycle("Project dependency architecture is valid.");
        }
    }

    private Inputs inputs() {
        return new Inputs(
                getDeclarations().get(),
                getConfigurationInheritance().get(),
                getConfigurationNames().get(),
                getAppProductionConfigurations().get(),
                getProjectNames().get(),
                getRequiredLifecycleTasks().get(),
                getWiredLifecycleTasks().get());
    }

    private static void verify(Inputs inputs) {
        List<DeclaredProjectEdge> declared = inputs.declarations().stream()
                .map(ProjectDependencyArchitectureTask::decodeEdge)
                .toList();
        List<Inheritance> inheritance = inputs.configurationInheritance().stream()
                .map(ProjectDependencyArchitectureTask::decodeInheritance)
                .toList();
        List<ProjectConfiguration> configurations = inputs.configurationNames().stream()
                .map(ProjectDependencyArchitectureTask::decodeConfiguration)
                .toList();
        validate(
                declared,
                inheritance,
                configurations,
                Set.copyOf(inputs.appProductionConfigurations()),
                Set.copyOf(inputs.projectNames()),
                Set.copyOf(inputs.requiredLifecycleTasks()),
                Set.copyOf(inputs.wiredLifecycleTasks()));
    }

    private static void validate(
            List<DeclaredProjectEdge> declared,
            List<Inheritance> inheritance,
            List<ProjectConfiguration> configurations,
            Set<String> productionConfigurations,
            Set<String> projects,
            Set<String> requiredLifecycleTasks,
            Set<String> wiredLifecycleTasks) {
        if (!projects.equals(EXPECTED_PROJECTS)) {
            throw new GradleException("PROJECT_INVENTORY: expected " + sorted(EXPECTED_PROJECTS)
                    + ", found " + sorted(projects));
        }
        for (DeclaredProjectEdge edge : declared) {
            if (edge.source().equals(":feature") || edge.target().equals(":feature")) {
                violation("FEATURE_CONTAINER_BOUNDARY", edge);
            }
        }
        Set<String> configured = new HashSet<>();
        configurations.forEach(configuration -> configured.add(encodeConfiguration(configuration)));
        Set<String> missingProductionConfigurations = new HashSet<>(productionConfigurations);
        missingProductionConfigurations.removeAll(configured);
        if (!missingProductionConfigurations.isEmpty()) {
            throw new GradleException("PRODUCTION_CONFIGURATION_INVENTORY: missing "
                    + sorted(missingProductionConfigurations));
        }
        if (!requiredLifecycleTasks.containsAll(MANDATORY_LIFECYCLE_TASKS)) {
            Set<String> missing = new HashSet<>(MANDATORY_LIFECYCLE_TASKS);
            missing.removeAll(requiredLifecycleTasks);
            throw new GradleException("LIFECYCLE_INVENTORY: missing " + sorted(missing));
        }
        boolean releaseTestConfigured = configurations.contains(
                new ProjectConfiguration(":app", "releaseAndroidTestCompileClasspath"));
        if (releaseTestConfigured && !requiredLifecycleTasks.containsAll(RELEASE_TEST_LIFECYCLE_TASKS)) {
            Set<String> missing = new HashSet<>(RELEASE_TEST_LIFECYCLE_TASKS);
            missing.removeAll(requiredLifecycleTasks);
            throw new GradleException("LIFECYCLE_INVENTORY: missing " + sorted(missing));
        }
        Set<String> missingLifecycleWiring = new HashSet<>(requiredLifecycleTasks);
        missingLifecycleWiring.removeAll(wiredLifecycleTasks);
        if (!missingLifecycleWiring.isEmpty()) {
            throw new GradleException("LIFECYCLE_WIRING: missing " + sorted(missingLifecycleWiring));
        }
        List<DeclaredProjectEdge> benchmarkTargets = declared.stream()
                .filter(edge -> edge.source().equals(":benchmark"))
                .toList();
        if (benchmarkTargets.size() != 1
                || !benchmarkTargets.get(0).configuration().equals("testedApks")
                || !benchmarkTargets.get(0).target().equals(":app")) {
            throw new GradleException(
                    "BENCHMARK_TARGET: expected :benchmark:testedApks -> :app, found " + benchmarkTargets);
        }

        Map<ProjectConfiguration, List<String>> parents = new HashMap<>();
        for (Inheritance edge : inheritance) {
            parents.computeIfAbsent(
                            new ProjectConfiguration(edge.project(), edge.configuration()),
                            ignored -> new ArrayList<>())
                    .add(edge.parent());
        }
        Map<ProjectConfiguration, List<DeclaredProjectEdge>> byDeclaration = new HashMap<>();
        for (DeclaredProjectEdge edge : declared) {
            byDeclaration.computeIfAbsent(
                            new ProjectConfiguration(edge.source(), edge.configuration()),
                            ignored -> new ArrayList<>())
                    .add(edge);
        }
        Set<EffectiveProjectEdge> effective = new LinkedHashSet<>();
        for (ProjectConfiguration configuration : configurations) {
            for (String inherited : inheritedConfigurations(configuration, parents)) {
                for (DeclaredProjectEdge edge : byDeclaration.getOrDefault(
                        new ProjectConfiguration(configuration.project(), inherited), List.of())) {
                    effective.add(new EffectiveProjectEdge(
                            edge.source(),
                            edge.configuration(),
                            configuration.configuration(),
                            edge.target()));
                }
            }
        }

        for (EffectiveProjectEdge edge : effective) {
            if (edge.source().equals(edge.target())) {
                if (isSanctionedSelfTestEdge(edge)) {
                    continue;
                }
                violation("SELF_DEPENDENCY", edge);
            }
            boolean sourceIsFeature = edge.source().startsWith(":feature:");
            boolean targetIsFeature = edge.target().startsWith(":feature:");
            if (sourceIsFeature && (targetIsFeature || edge.target().equals(":app"))) {
                violation("FEATURE_BOUNDARY", edge);
            }
            if (CAPABILITY_PROJECTS.contains(edge.source())
                    && (edge.target().equals(":app")
                            || targetIsFeature
                            || edge.target().equals(":design"))) {
                violation("CAPABILITY_BOUNDARY", edge);
            }
            if (edge.source().equals(":domain")) {
                violation("DOMAIN_BOUNDARY", edge);
            }
            if (edge.target().equals(":benchmark") && !isSanctionedAppBenchmarkTestEdge(edge)) {
                String effectiveIdentity = edge.source() + SEPARATOR + edge.configuration();
                violation(
                        edge.source().equals(":app")
                                        && edge.declaredConfiguration().equals("androidTestImplementation")
                                || productionConfigurations.contains(effectiveIdentity)
                                ? "BENCHMARK_PACKAGING"
                                : "BENCHMARK_DEPENDENCY",
                        edge);
            }
        }

        Map<String, Set<String>> graph = new LinkedHashMap<>();
        for (DeclaredProjectEdge edge : declared) {
            if (!isSanctionedSelfTestEdge(edge) && !isSanctionedHarnessCycleEdge(edge)) {
                graph.computeIfAbsent(edge.source(), ignored -> new LinkedHashSet<>()).add(edge.target());
            }
        }
        Set<String> nodes = new LinkedHashSet<>(graph.keySet());
        graph.values().forEach(nodes::addAll);
        Set<String> visiting = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        for (String node : nodes) {
            visit(node, graph, visiting, visited);
        }
    }

    private static Set<String> inheritedConfigurations(
            ProjectConfiguration configuration,
            Map<ProjectConfiguration, List<String>> parents) {
        Set<String> result = new LinkedHashSet<>();
        collectInherited(configuration.project(), configuration.configuration(), parents, result);
        return result;
    }

    private static void collectInherited(
            String project,
            String configuration,
            Map<ProjectConfiguration, List<String>> parents,
            Set<String> result) {
        if (!result.add(configuration)) {
            return;
        }
        for (String parent : parents.getOrDefault(
                new ProjectConfiguration(project, configuration), List.of())) {
            collectInherited(project, parent, parents, result);
        }
    }

    private static void visit(
            String project,
            Map<String, Set<String>> graph,
            Set<String> visiting,
            Set<String> visited) {
        if (visited.contains(project)) {
            return;
        }
        if (!visiting.add(project)) {
            List<String> cycle = new ArrayList<>(visiting);
            cycle.add(project);
            throw new GradleException("PROJECT_CYCLE: " + String.join(" -> ", cycle));
        }
        for (String target : graph.getOrDefault(project, Set.of())) {
            visit(target, graph, visiting, visited);
        }
        visiting.remove(project);
        visited.add(project);
    }

    private static void verifyNegativeControls(Inputs baseline) {
        mustReject("FEATURE_CONTAINER_BOUNDARY", withEdge(
                baseline, ":feature", "implementation", ":app"));
        mustReject("FEATURE_CONTAINER_BOUNDARY", withEdge(
                baseline, ":app", "implementation", ":feature"));
        mustReject("FEATURE_BOUNDARY", withEdge(
                baseline, ":feature:browse", "implementation", ":feature:viewer"));
        mustReject("FEATURE_BOUNDARY", withEdge(
                baseline, ":feature:browse", "androidTestImplementation", ":app"));
        mustReject("CAPABILITY_BOUNDARY", withEdge(
                baseline, ":media", "implementation", ":design"));
        mustReject("CAPABILITY_BOUNDARY", withEdge(
                baseline, ":library", "testImplementation", ":feature:browse"));
        mustReject("DOMAIN_BOUNDARY", withEdge(
                baseline, ":domain", "implementation", ":library"));
        mustReject("PROJECT_CYCLE", withEdge(
                baseline, ":design", "testImplementation", ":app"));
        mustReject("BENCHMARK_DEPENDENCY", withEdge(
                baseline, ":app", "implementation", ":benchmark"));

        Inputs appBenchmarkTest = withEdge(
                baseline, ":app", "androidTestImplementation", ":benchmark");
        verify(appBenchmarkTest);
        List<String> inheritedIntoProduction = new ArrayList<>(
                appBenchmarkTest.configurationInheritance());
        inheritedIntoProduction.add(":app" + SEPARATOR + "releaseRuntimeClasspath"
                + SEPARATOR + "androidTestImplementation");
        mustReject("BENCHMARK_PACKAGING", new Inputs(
                appBenchmarkTest.declarations(),
                inheritedIntoProduction,
                appBenchmarkTest.configurationNames(),
                appBenchmarkTest.appProductionConfigurations(),
                appBenchmarkTest.projectNames(),
                appBenchmarkTest.requiredLifecycleTasks(),
                appBenchmarkTest.wiredLifecycleTasks()));

        List<String> customConfigurations = new ArrayList<>(baseline.configurationNames());
        customConfigurations.add(encodeConfiguration(
                new ProjectConfiguration(":media", "contestRuntimeClasspath")));
        Inputs selfDependency = withEdge(
                baseline, ":media", "contestRuntimeClasspath", ":media");
        mustReject("SELF_DEPENDENCY", new Inputs(
                selfDependency.declarations(),
                selfDependency.configurationInheritance(),
                customConfigurations,
                selfDependency.appProductionConfigurations(),
                selfDependency.projectNames(),
                selfDependency.requiredLifecycleTasks(),
                selfDependency.wiredLifecycleTasks()));
        List<String> inheritedSelfIntoProduction = new ArrayList<>(
                baseline.configurationInheritance());
        String actualSelfTestConfiguration = baseline.declarations().stream()
                .map(ProjectDependencyArchitectureTask::decodeEdge)
                .filter(edge -> edge.source().equals(":app") && edge.target().equals(":app"))
                .map(DeclaredProjectEdge::configuration)
                .filter(SELF_TEST_DECLARATION_CONFIGURATIONS::contains)
                .findFirst()
                .orElseThrow();
        inheritedSelfIntoProduction.add(":app" + SEPARATOR + "releaseRuntimeClasspath"
                + SEPARATOR + actualSelfTestConfiguration);
        mustReject("SELF_DEPENDENCY", new Inputs(
                baseline.declarations(),
                inheritedSelfIntoProduction,
                baseline.configurationNames(),
                baseline.appProductionConfigurations(),
                baseline.projectNames(),
                baseline.requiredLifecycleTasks(),
                baseline.wiredLifecycleTasks()));

        List<String> wrongTarget = baseline.declarations().stream().map(encoded -> {
            DeclaredProjectEdge edge = decodeEdge(encoded);
            return edge.source().equals(":benchmark") && edge.configuration().equals("testedApks")
                    ? encodeEdge(new DeclaredProjectEdge(
                            edge.source(), edge.configuration(), ":feature:browse"))
                    : encoded;
        }).toList();
        mustReject("BENCHMARK_TARGET", new Inputs(
                wrongTarget,
                baseline.configurationInheritance(),
                baseline.configurationNames(),
                baseline.appProductionConfigurations(),
                baseline.projectNames(),
                baseline.requiredLifecycleTasks(),
                baseline.wiredLifecycleTasks()));

        List<String> unknownProject = new ArrayList<>(baseline.projectNames());
        unknownProject.add(":unreviewed-capability");
        mustReject("PROJECT_INVENTORY", new Inputs(
                baseline.declarations(),
                baseline.configurationInheritance(),
                baseline.configurationNames(),
                baseline.appProductionConfigurations(),
                unknownProject,
                baseline.requiredLifecycleTasks(),
                baseline.wiredLifecycleTasks()));

        List<String> missingWiring = new ArrayList<>(baseline.wiredLifecycleTasks());
        missingWiring.remove(":media:connectedDebugAndroidTest");
        mustReject("LIFECYCLE_WIRING", new Inputs(
                baseline.declarations(),
                baseline.configurationInheritance(),
                baseline.configurationNames(),
                baseline.appProductionConfigurations(),
                baseline.projectNames(),
                baseline.requiredLifecycleTasks(),
                missingWiring));
    }

    private static Inputs withEdge(
            Inputs inputs, String source, String configuration, String target) {
        List<String> declarations = new ArrayList<>(inputs.declarations());
        declarations.add(encodeEdge(new DeclaredProjectEdge(source, configuration, target)));
        return new Inputs(
                declarations,
                inputs.configurationInheritance(),
                inputs.configurationNames(),
                inputs.appProductionConfigurations(),
                inputs.projectNames(),
                inputs.requiredLifecycleTasks(),
                inputs.wiredLifecycleTasks());
    }

    private static void mustReject(String marker, Inputs inputs) {
        Throwable failure = null;
        try {
            verify(inputs);
        } catch (Throwable caught) {
            failure = caught;
        }
        if (!(failure instanceof GradleException)
                || failure.getMessage() == null
                || !failure.getMessage().contains(marker)) {
            throw new IllegalStateException(
                    "Negative control " + marker + " did not exercise its guard", failure);
        }
    }

    private static boolean isSanctionedSelfTestEdge(DeclaredProjectEdge edge) {
        return edge.source().equals(edge.target())
                && SELF_TEST_DECLARATION_CONFIGURATIONS.contains(edge.configuration());
    }

    private static boolean isSanctionedSelfTestEdge(EffectiveProjectEdge edge) {
        return edge.source().equals(edge.target())
                && SELF_TEST_DECLARATION_CONFIGURATIONS.contains(edge.declaredConfiguration())
                && isTestConfiguration(edge.configuration());
    }

    private static boolean isSanctionedAppBenchmarkTestEdge(EffectiveProjectEdge edge) {
        return edge.source().equals(":app")
                && edge.target().equals(":benchmark")
                && edge.declaredConfiguration().equals("androidTestImplementation")
                && (edge.configuration().equals("androidTestImplementation")
                        || edge.configuration().startsWith("debugAndroidTest")
                        || edge.configuration().startsWith("releaseAndroidTest"));
    }

    private static boolean isSanctionedHarnessCycleEdge(DeclaredProjectEdge edge) {
        return edge.source().equals(":benchmark")
                        && edge.configuration().equals("testedApks")
                        && edge.target().equals(":app")
                || edge.source().equals(":app")
                        && edge.configuration().equals("androidTestImplementation")
                        && edge.target().equals(":benchmark");
    }

    private static boolean isTestConfiguration(String configuration) {
        return configuration.startsWith("debugAndroidTest")
                || configuration.startsWith("debugUnitTest")
                || configuration.startsWith("releaseAndroidTest")
                || configuration.startsWith("releaseUnitTest");
    }

    private static void violation(String marker, DeclaredProjectEdge edge) {
        throw new GradleException(marker + ": " + edge.source() + ":"
                + edge.configuration() + " -> " + edge.target());
    }

    private static void violation(String marker, EffectiveProjectEdge edge) {
        throw new GradleException(marker + ": " + edge.source() + ":"
                + edge.configuration() + " -> " + edge.target());
    }

    private static DeclaredProjectEdge decodeEdge(String value) {
        String[] fields = split(value, 3);
        return new DeclaredProjectEdge(fields[0], fields[1], fields[2]);
    }

    private static Inheritance decodeInheritance(String value) {
        String[] fields = split(value, 3);
        return new Inheritance(fields[0], fields[1], fields[2]);
    }

    private static ProjectConfiguration decodeConfiguration(String value) {
        String[] fields = split(value, 2);
        return new ProjectConfiguration(fields[0], fields[1]);
    }

    private static String[] split(String value, int expectedSize) {
        String[] fields = value.split(SEPARATOR, -1);
        if (fields.length != expectedSize) {
            throw new IllegalArgumentException("Malformed project dependency architecture input");
        }
        return fields;
    }

    private static String encodeEdge(DeclaredProjectEdge edge) {
        return edge.source() + SEPARATOR + edge.configuration() + SEPARATOR + edge.target();
    }

    private static String encodeConfiguration(ProjectConfiguration configuration) {
        return configuration.project() + SEPARATOR + configuration.configuration();
    }

    private static List<String> sorted(Set<String> values) {
        return values.stream().sorted().toList();
    }

    private record Inputs(
            List<String> declarations,
            List<String> configurationInheritance,
            List<String> configurationNames,
            List<String> appProductionConfigurations,
            List<String> projectNames,
            List<String> requiredLifecycleTasks,
            List<String> wiredLifecycleTasks) {}

    private record DeclaredProjectEdge(String source, String configuration, String target) {}

    private record EffectiveProjectEdge(
            String source, String declaredConfiguration, String configuration, String target) {}

    private record Inheritance(String project, String configuration, String parent) {}

    private record ProjectConfiguration(String project, String configuration) {}
}
