package dev.levity.architecture;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchitectureTest {
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("dev.levity");

    @Test
    void modulesDoNotCycle() {
        ArchRule rule = slices().matching("dev.levity.modules.(*)..").should().beFreeOfCycles();
        rule.check(CLASSES);
    }

    @Test
    void servicesStayOffTheEdge() {
        ArchRule rule = noClasses().that().haveSimpleNameEndingWith("Commands")
                .should().dependOnClassesThat().resideInAnyPackage("jakarta.ws.rs..", "java.sql..");
        rule.check(CLASSES);
    }

    @Test
    void resourcesDoNotSeeRepositories() {
        ArchRule rule = noClasses().that().haveSimpleNameEndingWith("Resource")
                .should().dependOnClassesThat().haveSimpleNameEndingWith("Repository");
        rule.check(CLASSES);
    }

    @Test
    void domainDoesNotSeeInfrastructure() {
        ArchRule rule = noClasses().that().resideInAPackage("..domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "dev.levity.db..", "dev.levity.http..", "dev.levity.platform..", "jakarta.ws.rs..");
        rule.check(CLASSES);
    }

    @Test
    void coreAndDbDoNotImportModules() {
        ArchRule rule = noClasses().that().resideInAnyPackage("dev.levity.core..", "dev.levity.db..")
                .should().dependOnClassesThat().resideInAPackage("dev.levity.modules..");
        rule.check(CLASSES);
    }

    @Test
    void noRepositoryInterfaceForAFake() {
        ArchRule rule = noClasses().that().areInterfaces().should().haveSimpleNameEndingWith("Repository");
        rule.check(CLASSES);
    }

    @Test
    void repositoriesOnlyWriteTheirOwnTables() throws Exception {
        JsonNode owned = JsonMapper.builder().build().readTree(Path.of("architecture", "ownership.json").toFile());
        Pattern write = Pattern.compile("(?i)\\b(insert\\s+into|update|delete\\s+from|for\\s+update|for\\s+share)\\s+([a-z_]+)");
        List<String> violations = new ArrayList<>();
        try (var files = Files.walk(Path.of("src", "main", "java"))) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                try {
                    inspect(path, owned, write, violations);
                } catch (Exception ex) {
                    throw new IllegalStateException(path.toString(), ex);
                }
            });
        }
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    private static void inspect(Path path, JsonNode owned, Pattern write, List<String> violations) throws Exception {
        String source = Files.readString(path);
        String fileName = path.getFileName().toString().replace(".java", "");
        String module = moduleOf(path);
        if (module == null) {
            return;
        }
        JsonNode descriptor = owned.path("modules").path(module);
        if (descriptor.isMissingNode()) {
            return;
        }
        boolean readModel = false;
        for (JsonNode name : descriptor.path("readModels")) {
            if (fileName.equals(name.asText())) {
                readModel = true;
            }
        }
        Set<String> tables = new java.util.HashSet<>();
        for (JsonNode table : descriptor.path("tables")) {
            tables.add(table.asText());
        }
        String sql = source.toLowerCase(Locale.ROOT);
        Matcher matcher = write.matcher(sql);
        while (matcher.find()) {
            String verb = matcher.group(1);
            String table = matcher.group(2);
            if (table.equals("set") || table.equals("now") || table.equals("skip") || table.equals("returning")) {
                continue;
            }
            if (readModel) {
                violations.add(path + " read model writes " + table);
                continue;
            }
            if (!tables.contains(table)) {
                violations.add(path + " " + verb + " " + table);
            }
        }
    }

    private static String moduleOf(Path path) {
        String text = path.toString().replace('\\', '/');
        int marker = text.indexOf("/modules/");
        if (marker < 0) {
            if (text.contains("/platform/")) {
                return "platform";
            }
            return null;
        }
        String rest = text.substring(marker + "/modules/".length());
        return rest.substring(0, rest.indexOf('/'));
    }

    @Test
    void ownershipFileListsModules() throws Exception {
        JsonNode owned = JsonMapper.builder().build().readTree(Path.of("architecture", "ownership.json").toFile());
        assertTrue(owned.path("modules").path("identity").path("tables").size() > 0);
    }
}
