package com.jpinpoint.perf;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks repo wide conventions of the rules in the category files (Java and Kotlin). Mainly the tags, which PMD IntelliJ 2.2.0+
 * uses for the sustainability score: every rule has a sorted {@code tags} property, every rule about resource use has a
 * sustainability tag (or is listed as deliberately without one), and a Kotlin rule has the same tags as its Java counterpart.
 */
class RulesetConventionsTest {

    private static final Path CATEGORY_DIR = Paths.get("src/main/resources/category");

    private static final Set<String> RESOURCE_TAGS = Set.of("performance", "memory", "cpu", "io");

    private static final Set<String> SUSTAINABILITY_TAGS = Set.of("sustainability-high", "sustainability-medium", "sustainability-low");

    /**
     * Rules tagged with a resource tag, but deliberately without a sustainability tag: they are about
     * availability, resilience (timeouts), manageability or correctness rather than resource use (CPU, memory, I/O, energy).
     * See CONTRIBUTING.md, "Tags".
     */
    private static final Set<String> NO_SUSTAINABILITY_TAG = Set.of(
            "AvoidCommonPoolForBlockingCalls",               // availability, deadlock
            "AvoidCommonPoolForFutureAsync",                 // availability
            "AvoidCompletionServiceTake",                    // resilience, timeout
            "AvoidExecutorInvokeWithoutTimeout",             // resilience, timeout
            "AvoidFutureGetWithoutTimeout",                  // resilience, timeout
            "AvoidFutureJoinWithoutTimeout",                 // resilience, timeout
            "AvoidHardcodedConnectionConfig",                // manageability
            "AvoidMutableCollectionInParallelStreamForEach", // correctness
            "HttpClientBuilderWithoutTimeouts",              // resilience, timeout
            "HttpClientImproperConnectionTimeouts",          // resilience, timeout
            "MDCPutWithoutRemove",                           // correctness
            "UseExplicitKeyGeneratorForCacheable"            // correctness
    );

    private static final class RuleTags {
        private final String file;
        private final String name;
        private final String property;
        private final List<String> tags;

        RuleTags(String file, String name, String property, List<String> tags) {
            this.file = file;
            this.name = name;
            this.property = property;
            this.tags = List.copyOf(tags);
        }

        String name() {
            return name;
        }

        String property() {
            return property;
        }

        List<String> tags() {
            return tags;
        }

        String id() {
            return file + ": " + name;
        }
    }

    private static final List<RuleTags> JAVA_RULES = readRules(CATEGORY_DIR.resolve("java"));
    private static final List<RuleTags> KOTLIN_RULES = readRules(CATEGORY_DIR.resolve("kotlin"));

    @Test
    void everyRuleHasTagsProperty() {
        List<String> wrong = allRules()
                .filter(r -> !"tags".equals(r.property()) || r.tags().isEmpty())
                .map(r -> r.id() + (r.property() == null ? " has no tags property" : " has property '" + r.property() + "' instead of 'tags'"))
                .collect(Collectors.toList());
        assertTrue(wrong.isEmpty(), "Rules without a 'tags' property:\n" + String.join("\n", wrong));
    }

    @Test
    void tagsAreSorted() {
        List<String> unsorted = allRules()
                .filter(r -> !r.tags().equals(r.tags().stream().sorted().collect(Collectors.toList())))
                .map(r -> r.id() + " " + String.join(",", r.tags()))
                .collect(Collectors.toList());
        assertTrue(unsorted.isEmpty(), "Rules with tags that are not sorted alphabetically:\n" + String.join("\n", unsorted));
    }

    /**
     * The sonar-pmd plugin treats a rule with a name that contains "test" or "junit" (case-insensitive) as a rule
     * for test sources only, unless it has the {@code main-sources} tag. Then our rule would silently not run on main code.
     */
    @Test
    void ruleNameDoesNotMakeItATestRuleInSonar() {
        Pattern testName = Pattern.compile("test|junit", Pattern.CASE_INSENSITIVE);
        List<String> wrong = allRules()
                .filter(r -> testName.matcher(r.name()).find() && !r.tags().contains("main-sources"))
                .map(RuleTags::id)
                .collect(Collectors.toList());
        assertTrue(wrong.isEmpty(), "Rule names that Sonar treats as test-only rules, rename or add the 'main-sources' tag:\n" + String.join("\n", wrong));
    }

    @Test
    void resourceRulesHaveSustainabilityTag() {
        List<String> missing = allRules()
                .filter(r -> r.tags().stream().anyMatch(RESOURCE_TAGS::contains))
                .filter(r -> r.tags().stream().noneMatch(SUSTAINABILITY_TAGS::contains))
                .filter(r -> !NO_SUSTAINABILITY_TAG.contains(r.name()))
                .map(RuleTags::id)
                .collect(Collectors.toList());
        assertTrue(missing.isEmpty(), "Rules tagged performance/memory/cpu/io without a sustainability-high|medium|low tag."
                + " Add one, or add the rule to NO_SUSTAINABILITY_TAG when it is not about resource use:\n" + String.join("\n", missing));
    }

    @Test
    void exclusionListHasNoStaleEntries() {
        Map<String, RuleTags> byName = allRules().collect(Collectors.toMap(RuleTags::name, r -> r, (first, other) -> first));
        List<String> stale = NO_SUSTAINABILITY_TAG.stream()
                .filter(name -> {
                    RuleTags r = byName.get(name);
                    return r == null || r.tags().stream().anyMatch(SUSTAINABILITY_TAGS::contains);
                })
                .sorted()
                .collect(Collectors.toList());
        assertTrue(stale.isEmpty(), "NO_SUSTAINABILITY_TAG lists rules that do not exist or have a sustainability tag: " + stale);
    }

    @Test
    void atMostOneValidSustainabilityTag() {
        List<String> wrong = allRules()
                .filter(r -> r.tags().stream().filter(t -> t.startsWith("sustainability")).count() > 1
                        || r.tags().stream().anyMatch(t -> t.startsWith("sustainability") && !SUSTAINABILITY_TAGS.contains(t)))
                .map(r -> r.id() + " " + r.tags())
                .collect(Collectors.toList());
        assertTrue(wrong.isEmpty(), "Rules with more than one or an unknown sustainability tag:\n" + String.join("\n", wrong));
    }

    @Test
    void kotlinRuleHasSameTagsAsJavaCounterpart() {
        Map<String, RuleTags> java = JAVA_RULES.stream().collect(Collectors.toMap(RuleTags::name, r -> r, (first, other) -> first));
        List<String> different = new ArrayList<>();
        for (RuleTags kotlin : KOTLIN_RULES) {
            RuleTags counterpart = java.get(kotlin.name());
            if (counterpart != null && !new TreeSet<>(counterpart.tags()).equals(new TreeSet<>(kotlin.tags()))) {
                different.add(kotlin.id() + " " + kotlin.tags() + " <> Java " + counterpart.tags());
            }
        }
        assertEquals(List.of(), different, "Kotlin rules with other tags than the Java rule with the same name");
    }

    private static Stream<RuleTags> allRules() {
        return Stream.concat(JAVA_RULES.stream(), KOTLIN_RULES.stream());
    }

    private static List<RuleTags> readRules(Path dir) {
        try {
            return readRulesFrom(dir);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read the category files in " + dir.toAbsolutePath(), e);
        }
    }

    private static List<RuleTags> readRulesFrom(Path dir) throws Exception {
        List<Path> files;
        try (Stream<Path> paths = Files.list(dir)) {
            files = paths.filter(p -> p.toString().endsWith(".xml")).sorted().collect(Collectors.toList());
        }
        if (files.isEmpty()) {
            throw new IllegalStateException("No category files found in " + dir.toAbsolutePath());
        }
        List<RuleTags> rules = new ArrayList<>();
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        for (Path file : files) {
            Document doc = parse(factory, file);
            NodeList ruleNodes = doc.getElementsByTagNameNS("*", "rule");
            for (int i = 0; i < ruleNodes.getLength(); i++) {
                Element rule = (Element) ruleNodes.item(i);
                if (!rule.hasAttribute("name")) {
                    continue; // a reference to another rule
                }
                String property = null;
                List<String> tags = List.of();
                NodeList properties = rule.getElementsByTagNameNS("*", "property");
                for (int j = 0; j < properties.getLength(); j++) {
                    Element p = (Element) properties.item(j);
                    String name = p.getAttribute("name");
                    if ("tags".equals(name) || "tag".equals(name)) {
                        property = name;
                        tags = Arrays.stream(p.getAttribute("value").split(","))
                                .map(String::trim).filter(t -> !t.isEmpty())
                                .distinct()
                                .collect(Collectors.toList());
                    }
                }
                rules.add(new RuleTags(dir.getFileName() + "/" + file.getFileName(), rule.getAttribute("name"), property, tags));
            }
        }
        return rules;
    }

    private static Document parse(DocumentBuilderFactory factory, Path file) throws Exception {
        try {
            return factory.newDocumentBuilder().parse(file.toFile());
        } catch (IOException e) {
            throw new IOException("Cannot read " + file, e);
        }
    }
}
