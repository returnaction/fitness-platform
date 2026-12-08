package io.github.returnaction.fitness.challenge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Runs the packaged peer services with the Challenge classes under test on disposable PostgreSQL. */
class GatewayChallengeDetailAcceptanceTest {
    @Test
    void oneGatewayGetResolvesEveryProfileInOneAccountsRpc(@TempDir Path temp) throws Exception {
        Path root = Path.of("../..").toAbsolutePath().normalize();
        requirePackagedPeers(root);
        Path classpathFile = temp.resolve("challenge-classpath.txt");
        Files.writeString(classpathFile, System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));
        var fixture = new ProcessBuilder("python", "-X", "utf8",
                "services/challenge-service/src/test/resources/acceptance/gateway_challenge_detail.py");
        fixture.directory(root.toFile());
        fixture.environment().put("T007_CHALLENGE_CLASSPATH_FILE", classpathFile.toString());
        fixture.environment().remove("PYTHONOPTIMIZE");
        fixture.redirectErrorStream(true);
        Path log = temp.resolve("acceptance.log");
        fixture.redirectOutput(log.toFile());
        var process = fixture.start();
        int exitCode = process.waitFor();
        List<String> output = Files.readAllLines(log);
        output.stream().filter(line -> line.startsWith("GET 200;")).forEach(System.out::println);
        assertEquals(0, exitCode, () -> String.join("\n", output.subList(Math.max(0, output.size() - 12), output.size())));
        assertTrue(output.stream().anyMatch(line -> line.startsWith(
                "GET 200; RPC=1 IDs=200 order=matched profiles=200 state=OPEN ")),
                "Missing Accounts observation for the 200-member pre-join GET");
        assertTrue(output.stream().anyMatch(line -> line.startsWith(
                "GET 200; RPC=1 IDs=111000 order=matched profiles=111000 state=ACTIVE ")),
                "Missing complete roster for the RPC exceeding 4 MiB in both directions");
    }

    // The full verify reactor packages these four services before Challenge. A module-only verify does not.
    private static void requirePackagedPeers(Path root) throws IOException {
        for (String peer : List.of("gateway-service", "identity-service", "accounts-service", "coins-service")) {
            Path target = root.resolve("services").resolve(peer).resolve("target");
            String reason = "Full-reactor acceptance requires packaged " + peer;
            assumeTrue(Files.isDirectory(target), reason);
            var jarName = target.getFileSystem().getPathMatcher("glob:" + peer + "-*.jar");
            try (var files = Files.list(target)) {
                assumeTrue(files.filter(Files::isRegularFile).anyMatch(file -> jarName.matches(file.getFileName())),
                        reason);
            }
        }
    }
}
