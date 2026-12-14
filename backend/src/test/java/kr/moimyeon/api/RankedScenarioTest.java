package kr.moimyeon.api;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class RankedScenarioTest {
    static Stream<Path> scenarios() throws Exception {
        try (var files = Files.list(Path.of("ranked-scenarios"))) {
            return files.filter(p -> p.toString().endsWith(".txt")).sorted().toList().stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    void expectedOpeningAndAssignment(Path scenario) throws Exception {
        RankedScenario.main(new String[]{scenario.toString()});
    }
}
