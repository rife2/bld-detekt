/*
 * Copyright 2023-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package rife.bld.extension;

import org.assertj.core.api.AutoCloseableSoftAssertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.NullSource;
import rife.bld.blueprints.BaseProjectBlueprint;
import rife.bld.dependencies.Repository;
import rife.bld.dependencies.VersionNumber;
import rife.bld.dependencies.exceptions.ArtifactNotFoundException;
import rife.bld.extension.detekt.*;
import rife.bld.operations.exceptions.ExitStatusException;
import rife.bld.testing.CouldFail;
import rife.bld.testing.LoggingExtension;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

@ExtendWith(LoggingExtension.class)
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
class DetektOperationTests {

    @RegisterExtension
    @SuppressWarnings("unused")
    private static final LoggingExtension loggingExtension = new LoggingExtension(DetektOperation.class.getName());

    @Test
    void allOverloadedMethods() {
        // Test File, Path, and String overloads
        var baseFile = new File("/tmp/base");
        var baselinePath = Path.of("/tmp/baseline.xml");
        var configResourceString = "my-config.yml";
        var generateConfigFile = new File("/tmp/detekt.yml");
        var jdkHomePath = Path.of("/opt/jdk-21");

        var op = new DetektOperation()
                .basePath(baseFile)
                .baseline(baselinePath)
                .configResource(configResourceString)
                .generateConfig(generateConfigFile)
                .jdkHome(jdkHomePath);

        assertThat(op.basePath()).isEqualTo(baseFile.getAbsolutePath());
        assertThat(op.baseline()).isEqualTo(baselinePath.toFile().getAbsolutePath());
        assertThat(op.configResource()).isEqualTo(configResourceString);
        assertThat(op.generateConfig()).isEqualTo(generateConfigFile.getAbsolutePath());
        assertThat(op.jdkHome()).isEqualTo(jdkHomePath.toFile().getAbsolutePath());

        // Test collection overloads
        var inputFile = new File("input.kt");
        var pluginPath = Path.of("plugin.jar");
        var configString = "config.yml";
        var classpathString = "cp.jar";

        op.input(inputFile)
                .plugins(pluginPath)
                .config(configString)
                .classPath(classpathString);

        assertThat(op.input()).extracting(File::getPath).contains("input.kt");
        assertThat(op.plugins()).extracting(File::getPath).contains("plugin.jar");
        assertThat(op.config()).extracting(File::getPath).contains("config.yml");
        assertThat(op.classPath()).extracting(File::getPath).contains("cp.jar");
    }

    @Test
    void executeNoProject() {
        var op = new DetektOperation();
        assertThatCode(op::execute).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("project must not be null");
    }

    @Nested
    @DisplayName("ArgFile Tests")
    class ArgFileTests {

        @TempDir
        Path tempDir;

        @Test
        @DisplayName("Does not use @argfile when command line is short")
        void argFileNotUsedWhenCommandLineShort() throws IOException {
            var libBld = tempDir.resolve("lib/bld");
            Files.createDirectories(libBld);
            Files.writeString(libBld.resolve("detekt-cli-1.23.8-all.jar"), "dummy");

            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .input(new File("src/main.kt"))
                    .config("detekt.yml");

            var cmd = op.executeConstructProcessCommandList();

            assertThat(cmd.size()).isGreaterThan(2); // normal expanded command
            assertThat(cmd).noneMatch(s -> s.startsWith("@"));
            assertThat(cmd).contains("--input", new File("src/main.kt").getAbsolutePath());
        }

        @Test
        @DisplayName("Uses @argfile when command line exceeds 30000 chars")
        void argFileUsedWhenCommandLineTooLong() throws IOException {
            // Create a fake lib/bld dir with one Detekt jar
            var libBld = tempDir.resolve("lib/bld");
            Files.createDirectories(libBld);
            var detektJar = libBld.resolve("detekt-cli-1.23.8-all.jar");
            Files.writeString(detektJar, "dummy");

            var op = new DetektOperation().fromProject(
                    new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"));

            // Force a huge --input list to blow past 30k chars
            var longInputs = new ArrayList<File>();
            var basePath = tempDir.resolve("src");
            Files.createDirectories(basePath);
            // ~400 files * ~80 chars each = ~32k just for --input
            for (int i = 0; i < 400; i++) {
                var f = basePath.resolve(
                        "VeryLongPackageNameToEnsureWeExceedTheCommandLineLimitFile" + i + ".kt");
                Files.createFile(f);
                longInputs.add(f.toFile());
            }
            op.input(longInputs);

            var cmd = op.executeConstructProcessCommandList();

            assertThat(cmd).hasSize(2);
            assertThat(cmd.get(0)).matches(".*java(\\.exe)?$");
            assertThat(cmd.get(1)).startsWith("@");

            // Verify the argfile exists and contains expected content
            var argfilePath = Path.of(cmd.get(1).substring(1));
            assertThat(argfilePath).exists();
            var content = Files.readString(argfilePath);
            assertThat(content)
                    .contains("-cp")
                    .containsPattern("detekt-cli-.*\\.jar")
                    .contains("dev.detekt.cli.Main")
                    .contains("--input")
                    .contains("VeryLongPackageNameToEnsureWeExceedTheCommandLineLimitFile399.kt");

            // Verify quoting: create a path with spaces to ensure it's wrapped in quotes
            var spaced = basePath.resolve("path with spaces").resolve("File With Spaces.kt");
            Files.createDirectories(spaced.getParent());
            Files.createFile(spaced);
            op.input(spaced);

            var cmd2 = op.executeConstructProcessCommandList();
            var argFile2 = Path.of(cmd2.get(1).substring(1));
            var content2 = Files.readString(argFile2);
            assertThat(content2).contains("\"" + spaced.toAbsolutePath() + "\"");
        }
    }

    @Nested
    @DisplayName("Config Tests")
    class ConfigTests {

        private final File bar = new File("bar");
        private final File foo = new File("foo");

        @Test
        void configAsFileArray() {
            var op = new DetektOperation();
            op.config(foo, bar);
            assertThat(op.config()).contains(foo, bar);
        }

        @Test
        void configAsFileList() {
            var op = new DetektOperation();
            op.config(List.of(foo, bar));
            assertThat(op.config()).contains(foo, bar);
        }

        @Test
        void configAsPathArray() {
            var op = new DetektOperation();
            op = op.config(foo.toPath(), bar.toPath());
            assertThat(op.config()).contains(foo, bar);
        }

        @Test
        void configAsPathList() {
            var op = new DetektOperation();
            op.configPaths(List.of(foo.toPath(), bar.toPath()));
            assertThat(op.config()).as("Path...").contains(foo, bar);
        }

        @Test
        void configAsStringArray() {
            var op = new DetektOperation();
            op.config("foo", "bar");
            assertThat(op.config()).contains(foo, bar);
        }

        @Test
        void configAsStringList() {
            var op = new DetektOperation();
            op.configStrings(List.of("foo", "bar"));
            assertThat(op.config()).contains(foo, bar);
        }

        @Test
        void configResourceAsFile() {
            var op = new DetektOperation();
            op.configResource(foo);
            assertThat(op.configResource()).isEqualTo("foo");
        }

        @Test
        void configResourceAsPath() {
            var op = new DetektOperation();
            op = op.configResource(bar.toPath());
            assertThat(op.configResource()).isEqualTo("bar");
        }

        @Test
        void configResourceAsString() {
            var op = new DetektOperation();
            op.configResource("foo");
            assertThat(op.configResource()).isEqualTo("foo");
        }
    }

    @Nested
    @DisplayName("Example Tests")
    class ExampleTests {

        @TempDir
        private File tmpDir;

        @Test
        void exampleBaseline() throws IOException, ExitStatusException, InterruptedException {
            var baseline = new File(tmpDir, "examples/src/test/resources/detekt-baseline.xml");
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .baseline(baseline)
                    .createBaseline(true);

            op.execute();
            assertThat(baseline).exists();
        }

        @Test
        void exampleReports() {
            var html = new File(tmpDir, "report.html");
            var checkstyle = new File(tmpDir, "report.txt");
            var md = new File(tmpDir, "report.md");
            var sarif = new File(tmpDir, "report.sarif");

            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .report(new Report(ReportId.CHECKSTYLE, checkstyle.getAbsolutePath()))
                    .report(new Report(ReportId.HTML, html.getAbsolutePath()))
                    .report(new Report(ReportId.MARKDOWN, md.getAbsolutePath()))
                    .report(new Report(ReportId.SARIF, sarif.getAbsolutePath()));

            assertThatThrownBy(op::execute).isInstanceOf(ExitStatusException.class);

            List.of(checkstyle, html, md, sarif).forEach(it -> assertThat(it).exists());
        }

        @Test
        void examplesExecute() {
            var html = new File(tmpDir, "examples.html");
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .report(new Report(ReportId.HTML, html.getAbsolutePath()))
                    .debug(true);
            assertThatThrownBy(op::execute).isInstanceOf(ExitStatusException.class);
            assertThat(html).exists();
        }

        @Test
        @CouldFail(withExceptions = ArtifactNotFoundException.class)
        void examplesExecuteWithSandboxMirror() throws ExitStatusException, IOException, InterruptedException {
            var md = new File(tmpDir, "examples.md");
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .repository(Repository.GOOGLE_MAVEN_CENTRAL)
                    .baseline("src/test/resources/detekt-baseline.xml")
                    .report(new Report(ReportId.MARKDOWN, md.getAbsolutePath()))
                    .debug(true);
            op.execute();
            assertThat(md).exists();
        }

        @Test
        void examplesExecuteWithSandboxRepositories() {
            var checkstyle = new File(tmpDir, "examples.txt");
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .repository(List.of(Repository.GOOGLE_MAVEN_CENTRAL, Repository.MAVEN_CENTRAL))
                    .report(new Report(ReportId.CHECKSTYLE, checkstyle.getAbsolutePath()))
                    .debug(true);
            assertThatThrownBy(op::execute).isInstanceOf(ExitStatusException.class);
            assertThat(checkstyle).exists();
        }
    }

    @Nested
    @DisplayName("Options Tests")
    class OptionsTests {

        private final File bar = new File("bar");
        private final File foo = new File("foo");

        @Test
        @EnabledOnOs(OS.LINUX)
        @SuppressWarnings({"PMD.AvoidInstantiatingObjectsInLoops", "PMD.ControlFlowInTest"})
        void checkAllParameters() throws IOException {
            var args = Files.readAllLines(Paths.get("src", "test", "resources", "detekt-args.txt"));

            assertThat(args).as("arguments should not be empty").isNotEmpty();

            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .allRules(true)
                    .analysisMode(AnalysisMode.FULL)
                    .apiVersion(ApiVersion.V_2_5)
                    .autoCorrect(true)
                    .basePath("basePath")
                    .basePath(new File("basePath"))
                    .baseline("baseline")
                    .buildUponDefaultConfig(true)
                    .classPath(new File("path1"))
                    .classPath("path2", "path3")
                    .classPath(List.of(new File("path4"), new File("path5")))
                    .config(new File("config1"))
                    .config("config2", "config3")
                    .config(List.of(new File("config4"), new File("config5")))
                    .configResource("configResource")
                    .configResource(new File("configResource"))
                    .createBaseline(true)
                    .debug(true)
                    .disableDefaultRuleSets(true)
                    .excludes(List.of("excludes1", "excludes2"))
                    .excludes("excludes3", "excludes4")
                    .failOnSeverity(Severity.WARNING)
                    .generateConfig("foo")
                    .includes(List.of("includes1", "includes2"))
                    .includes("includes3", "includes4", "includes5")
                    .input(new File("input1"))
                    .input("input2", "input3")
                    .input(List.of(new File("input4"), new File("input5")))
                    .jdkHome("jdkHome")
                    .jvmTarget(JvmTarget.JVM_20)
                    .languageVersion(LanguageVersion.V_2_0)
                    .parallel(true)
                    .plugins(new File("jar1"))
                    .plugins("jar2", "jar3")
                    .plugins(List.of(new File("jar4"), new File("jar5")))
                    .report(new Report(ReportId.HTML, "reports"));

            assertThat(op.excludes()).as("excludes[]").containsExactly(".*/build/.*", ".*/resources/.*",
                    "excludes1", "excludes2", "excludes3", "excludes4");

            try (var softly = new AutoCloseableSoftAssertions()) {
                for (var i = 1; i < 6; i++) {
                    softly.assertThat(op.classPath()).as("classPath[%s]", i).hasSize(5)
                            .contains(new File("path" + i));
                    softly.assertThat(op.config()).as("config[%s]", i).hasSize(5)
                            .contains(new File("config" + i));
                    softly.assertThat(op.includes()).as("includes[%s]", i).hasSize(5)
                            .contains("includes" + i);
                    softly.assertThat(op.input()).as("input[%s]", i).hasSize(5)
                            .contains(new File("input" + i));
                    softly.assertThat(op.plugins()).as("plugins[%s]", i).hasSize(5)
                            .contains(new File("jar" + i));
                }

                var params = op.executeConstructProcessCommandList();
                for (var p : args) {
                    var found = false;
                    for (var a : params) {
                        if (a.startsWith(p)) {
                            found = true;
                            break;
                        }
                    }
                    softly.assertThat(found).as("%s not found.", p).isTrue();
                }
            }
        }

        @Nested
        @DisplayName("Base Path Tests")
        class BasePathTests {

            @Test
            void basePathAsFile() {
                var op = new DetektOperation();
                op.basePath(foo);
                assertThat(op.basePath()).isEqualTo(foo.getAbsolutePath());
            }

            @Test
            void basePathAsPath() {
                var op = new DetektOperation();
                op = op.basePath(bar.toPath());
                assertThat(op.basePath()).isEqualTo(bar.getAbsolutePath());
            }

            @Test
            void basePathAsString() {
                var op = new DetektOperation();
                op.basePath("foo");
                assertThat(op.basePath()).isEqualTo("foo");
            }
        }

        @Nested
        @DisplayName("Baseline Tests")
        class BaselineTests {

            @Test
            void baselineAsFile() {
                var op = new DetektOperation();
                op.baseline(foo);
                assertThat(op.baseline()).isEqualTo(foo.getAbsolutePath());
            }

            @Test
            void baselineAsPath() {
                var op = new DetektOperation();
                op = op.baseline(bar.toPath());
                assertThat(op.baseline()).isEqualTo(bar.getAbsolutePath());
            }

            @Test
            void baselineAsString() {
                var op = new DetektOperation();
                op.baseline("foo");
                assertThat(op.baseline()).isEqualTo("foo");
            }
        }

        @Nested
        @DisplayName("ClassPath Tests")
        class ClassPathTests {

            @Test
            void classPathAsFileArray() {
                var op = new DetektOperation();
                op.classPath(foo, bar);
                assertThat(op.classPath()).contains(foo, bar);
            }

            @Test
            void classPathAsFileList() {
                var op = new DetektOperation();
                op.classPath(List.of(foo, bar));
                assertThat(op.classPath()).contains(foo, bar);
            }

            @Test
            void classPathAsPathArray() {
                var op = new DetektOperation();
                op = op.classPath(foo.toPath(), bar.toPath());
                assertThat(op.classPath()).contains(foo, bar);
            }

            @Test
            void classPathAsPathList() {
                var op = new DetektOperation();
                op.classPathPaths(List.of(foo.toPath(), bar.toPath()));
                assertThat(op.classPath()).contains(foo, bar);
            }

            @Test
            void classPathAsStingArray() {
                var op = new DetektOperation();
                op.classPath("foo", "bar");
                assertThat(op.classPath()).contains(foo, bar);
            }

            @Test
            void classPathAsStringList() {
                var op = new DetektOperation();
                op.classPathStrings(List.of("foo", "bar"));
                assertThat(op.classPath()).contains(foo, bar);
            }
        }

        @Nested
        @DisplayName("Generate Config Tests")
        class GenerateConfigTests {

            @Test
            void generateConfigAsFile() {
                var op = new DetektOperation();
                op.generateConfig(foo);
                assertThat(op.generateConfig()).isEqualTo(foo.getAbsolutePath());
            }

            @Test
            void generateConfigAsPath() {
                var op = new DetektOperation();
                op = op.generateConfig(bar.toPath());
                assertThat(op.generateConfig()).isEqualTo(bar.getAbsolutePath());
            }

            @Test
            void generateConfigAsString() {
                var op = new DetektOperation();
                op.generateConfig("foo");
                assertThat(op.generateConfig()).isEqualTo("foo");
            }
        }

        @Nested
        @DisplayName("Input Tests")
        class InputTests {

            @Test
            void inputAsFileArray() {
                var op = new DetektOperation();
                op.input(foo, bar);
                assertThat(op.input()).contains(foo, bar);
            }

            @Test
            void inputAsFileList() {
                var op = new DetektOperation();
                op.input(List.of(foo, bar));
                assertThat(op.input()).contains(foo, bar);
            }

            @Test
            void inputAsPathArray() {
                var op = new DetektOperation();
                op = op.input(foo.toPath(), bar.toPath());
                assertThat(op.input()).contains(foo, bar);
            }

            @Test
            void inputAsPathList() {
                var op = new DetektOperation();
                op.inputPaths(List.of(foo.toPath(), bar.toPath()));
                assertThat(op.input()).contains(foo, bar);
            }

            @Test
            void inputAsStringArray() {
                var op = new DetektOperation();
                op.input("foo", "bar");
                assertThat(op.input()).contains(foo, bar);
            }

            @Test
            void inputAsStringList() {
                var op = new DetektOperation();
                op.inputStrings(List.of("foo", "bar"));
                assertThat(op.input()).contains(foo, bar);
            }
        }

        @Nested
        @DisplayName("JdkHome Tests")
        class JdkHomeTests {

            @Test
            void jdkHomeAsFile() {
                var op = new DetektOperation();
                op = op.jdkHome(foo);
                assertThat(op.jdkHome()).isEqualTo(foo.getAbsolutePath());
            }

            @Test
            void jdkHomeAsPath() {
                var op = new DetektOperation();
                op = op.jdkHome(bar.toPath());
                assertThat(op.jdkHome()).isEqualTo(bar.getAbsolutePath());
            }

            @Test
            void jdkHomeAsString() {
                var op = new DetektOperation();
                op.jdkHome("foo");
                assertThat(op.jdkHome()).isEqualTo("foo");
            }
        }

        @Nested
        @DisplayName("Plugins Tests")
        class PluginsTests {

            @Test
            void pluginsAsFileArray() {
                var op = new DetektOperation();
                op.plugins(foo, bar);
                assertThat(op.plugins()).contains(foo, bar);
            }

            @Test
            void pluginsAsFileList() {
                var op = new DetektOperation();
                op.plugins(List.of(foo, bar));
                assertThat(op.plugins()).contains(foo, bar);
            }

            @Test
            void pluginsAsPathArray() {
                var op = new DetektOperation();
                op = op.plugins(foo.toPath(), bar.toPath());
                assertThat(op.plugins()).contains(foo, bar);
            }

            @Test
            void pluginsAsPathList() {
                var op = new DetektOperation();
                op.pluginsPaths(List.of(foo.toPath(), bar.toPath()));
                assertThat(op.plugins()).contains(foo, bar);
            }

            @Test
            void pluginsAsStringArray() {
                var op = new DetektOperation();
                op.plugins("foo", "bar");
                assertThat(op.plugins()).contains(foo, bar);
            }

            @Test
            void pluginsAsStringList() {
                var op = new DetektOperation();
                op.pluginsStrings(List.of("foo", "bar"));
                assertThat(op.plugins()).contains(foo, bar);
            }
        }

        @Nested
        @DisplayName("Version Tests")
        class VersionTests {

            @Test
            void defaultVersion() {
                assertThat(new DetektOperation().version()).isEqualTo(DetektOperation.DEFAULT_VERSION);
            }

            @Test
            void versionAsString() {
                var op = new DetektOperation();
                op.version("2.0.0-alpha.5");
                assertThat(op.version()).isEqualTo(new VersionNumber(2, 0, 0, "alpha.5"));
            }

            @Test
            void versionAsVersionNumber() {
                var version = new VersionNumber(2, 0, 0, "alpha.5");
                var op = new DetektOperation();
                op = op.version(version);
                assertThat(op.version()).isSameAs(version);
            }
        }
    }

    @Nested
    @DisplayName("Process Command List Tests")
    class ProcessCommandListTests {

        @Test
        void processCommandListWithBooleanFlags() {
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .allRules(true)
                    .autoCorrect(true)
                    .buildUponDefaultConfig(true)
                    .createBaseline(true)
                    .debug(true)
                    .disableDefaultRuleSets(true)
                    .parallel(true);

            var commandList = op.executeConstructProcessCommandList();

            assertThat(commandList).contains(
                    "--all-rules",
                    "--auto-correct",
                    "--build-upon-default-config",
                    "--create-baseline",
                    "--debug",
                    "--disable-default-rulesets",
                    "--parallel"
            );
        }

        @Test
        void processCommandListWithCollectionFlags() {
            var input1 = new File("/src/main/Input1.kt");
            var input2 = new File("/src/main/Input2.kt");
            var plugin1 = new File("/plugins/plugin1.jar");
            var plugin2 = new File("/plugins/plugin2.jar");
            var config1 = new File("detekt.yml");
            var config2 = new File("detekt-override.yml");
            var cp1 = new File("lib/dep1.jar");
            var cp2 = new File("lib/dep2.jar");

            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .input(input1, input2)
                    .plugins(plugin1, plugin2)
                    .config(config1, config2)
                    .classPath(cp1, cp2)
                    .includes(".*Include.*", ".*Keep.*")
                    .excludes(".*Exclude.*"); // Note: fromProject adds defaults, so we test adding more

            var commandList = op.executeConstructProcessCommandList();

            assertThat(commandList).contains("--input", input1.getAbsolutePath());
            assertThat(commandList).contains("--input", input2.getAbsolutePath());
            assertThat(commandList).contains("--plugins", plugin1.getAbsolutePath());
            assertThat(commandList).contains("--plugins", plugin2.getAbsolutePath());
            assertThat(commandList).contains("--config", config1.getAbsolutePath() + File.pathSeparator + config2.getAbsolutePath());
            assertThat(commandList).contains("--classpath", cp1.getAbsolutePath() + File.pathSeparator + cp2.getAbsolutePath());
            assertThat(commandList).contains("--includes", ".*Include.*,.*Keep.*");
            assertThat(commandList).contains("--excludes", ".*/build/.*,.*/resources/.*,.*Exclude.*");
        }

        @Test
        void processCommandListWithDefaultVersion() {
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"));

            var commandList = op.executeConstructProcessCommandList();
            var classpath = commandList.get(commandList.indexOf("-cp") + 1);

            assertThat(classpath).contains("detekt-cli-" + DetektOperation.DEFAULT_VERSION);
        }

        @Test
        void processCommandListWithPathAndStringFlags() {
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .basePath("/tmp/base")
                    .baseline("/tmp/baseline.xml")
                    .configResource("my-config.yml")
                    .jdkHome("/opt/jdk")
                    .jvmTarget(JvmTarget.JVM_17)
                    .generateConfig("/tmp/gen.yml")
                    .languageVersion(LanguageVersion.V_2_4);

            var commandList = op.executeConstructProcessCommandList();

            assertThat(commandList).contains(
                    "--base-path", "/tmp/base",
                    "--baseline", "/tmp/baseline.xml",
                    "--config-resource", "my-config.yml",
                    "--jdk-home", "/opt/jdk",
                    "--jvm-target", "17",
                    "--generate-config", "/tmp/gen.yml",
                    "--language-version", "2.4"
            );
        }

        @Test
        void processCommandListWithReports() {
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .report(new Report(ReportId.CHECKSTYLE, "/reports/detekt.txt"),
                            new Report(ReportId.HTML, "/reports/detekt.html"));

            var commandList = op.executeConstructProcessCommandList();

            assertThat(commandList).contains(
                    "--report", "checkstyle:/reports/detekt.txt",
                    "--report", "html:/reports/detekt.html"
            );
        }

        @Test
        void processCommandListWithVersion() {
            var version = new VersionNumber(2, 0, 0, "alpha.5");
            var op = new DetektOperation()
                    .fromProject(new BaseProjectBlueprint(new File("examples"), "com.example",
                            "example", "Example"))
                    .version(version);

            var commandList = op.executeConstructProcessCommandList();
            var classpath = commandList.get(commandList.indexOf("-cp") + 1);

            assertThat(classpath).contains("detekt-cli-" + version);
        }
    }

    @Nested
    @DisplayName("Validation Tests")
    @SuppressWarnings("DataFlowIssue")
    class ValidationTests {

        @Test
        void analysisModeWithNull() {
            assertThatThrownBy(() -> new DetektOperation().analysisMode(null))
                    .isInstanceOf(NullPointerException.class);
        }

        @Test
        void apiVersionWithNullIsAllowed() {
            var op = new DetektOperation().apiVersion(ApiVersion.V_2_0);
            assertThatCode(() -> op.apiVersion(null)).doesNotThrowAnyException();
        }

        @ParameterizedTest
        @EmptySource
        void basePathWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().basePath(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void basePathWithNull() {
            assertThatThrownBy(() -> new DetektOperation().basePath((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().basePath((File) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().basePath((Path) null))
                    .isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void baselineWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().baseline(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void baselineWithNull() {
            assertThatThrownBy(() -> new DetektOperation().baseline((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().baseline((File) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().baseline((Path) null))
                    .isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void classPathWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().classPath(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().classPathPaths(List.of()))
                    .as("paths list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().classPathStrings(List.of()))
                    .as("strings list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void classPathWithNull(File arg) {
            assertThatThrownBy(() -> new DetektOperation().classPath(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath(new File("foo"), arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath(List.of(new File("foo"), arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath((File[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().classPath((Collection<File>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void configResourceWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().configResource(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void configResourceWithNull() {
            assertThatThrownBy(() -> new DetektOperation().configResource((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().configResource((File) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().configResource((Path) null))
                    .isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void configWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().config(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().config("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().config(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().configPaths(List.of()))
                    .as("paths list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().configStrings(List.of()))
                    .as("strings list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void configWithNull(File arg) {
            assertThatThrownBy(() -> new DetektOperation().config(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().config(new File("foo"), arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().config(List.of(new File("foo"), arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().config((File[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().config((Collection<File>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void excludesWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().excludes(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes(List.of("foo", arg)))
                    .as("list has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void excludesWithNull(String arg) {
            assertThatThrownBy(() -> new DetektOperation().excludes(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes("foo", arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes(List.of("foo", arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes((String[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().excludes((Collection<String>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @Test
        void failOnSeverityWithNull() {
            assertThatThrownBy(() -> new DetektOperation().failOnSeverity(null))
                    .isInstanceOf(NullPointerException.class);
        }

        @Test
        void fromProjectWithNull() {
            assertThatThrownBy(() -> new DetektOperation().fromProject(null))
                    .isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void generateConfigWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().generateConfig(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void generateConfigWithNull() {
            assertThatThrownBy(() -> new DetektOperation().generateConfig((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().generateConfig((File) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().generateConfig((Path) null))
                    .isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void includesWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().includes(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().includes("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().includes(List.of("foo", arg)))
                    .as("list has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().includes(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void includesWithNull(String arg) {
            assertThatThrownBy(() -> new DetektOperation().includes(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().includes("foo", arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().includes(List.of("foo", arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().includes((String[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().includes((Collection<String>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void inputWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().input(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().input("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().input(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().inputPaths(List.of()))
                    .as("paths list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().inputStrings(List.of()))
                    .as("strings list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void inputWithNull(File arg) {
            assertThatThrownBy(() -> new DetektOperation().input(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().input(new File("foo"), arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().input(List.of(new File("foo"), arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().input((File[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().input((Collection<File>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void jdkHomeWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().jdkHome(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void jdkHomeWithNull() {
            assertThatThrownBy(() -> new DetektOperation().jdkHome((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().jdkHome((File) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().jdkHome((Path) null))
                    .isInstanceOf(NullPointerException.class);
        }

        @Test
        void jvmTargetWithNull() {
            assertThatThrownBy(() -> new DetektOperation().jvmTarget(null))
                    .isInstanceOf(NullPointerException.class);
        }

        @Test
        void languageVersionWithNullIsAllowed() {
            // languageVersion has no default -> @Nullable, null should clear it
            var op = new DetektOperation().languageVersion(LanguageVersion.V_2_0);
            assertThatCode(() -> op.languageVersion(null)).doesNotThrowAnyException();
            assertThat(op.executeConstructProcessCommandList()).doesNotContain("--language-version");
        }

        @ParameterizedTest
        @EmptySource
        void pluginsWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().plugins(arg))
                    .as("varargs with empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins("foo", arg))
                    .as("array has empty element").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins(List.of()))
                    .as("list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().pluginsPaths(List.of()))
                    .as("paths list is empty").isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new DetektOperation().pluginsStrings(List.of()))
                    .as("strings list is empty").isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest
        @NullSource
        void pluginsWithNull(File arg) {
            assertThatThrownBy(() -> new DetektOperation().plugins(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins(new File("foo"), arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins(List.of(new File("foo"), arg)))
                    .as("list has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins((File[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().plugins((Collection<File>) null))
                    .as("collection is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @NullSource
        void reportWithNull(Report arg) {
            assertThatThrownBy(() -> new DetektOperation().report(arg))
                    .as("varargs with null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().report(new Report(ReportId.CHECKSTYLE, "out.txt"), arg))
                    .as("array has null element").isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().report((Report[]) null))
                    .as("array is null").isInstanceOf(NullPointerException.class);
        }

        @ParameterizedTest
        @EmptySource
        void versionWithEmpty(String arg) {
            assertThatThrownBy(() -> new DetektOperation().version(arg))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void versionWithNull() {
            assertThatThrownBy(() -> new DetektOperation().version((String) null))
                    .isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new DetektOperation().version((VersionNumber) null))
                    .isInstanceOf(NullPointerException.class);
        }
    }
}
