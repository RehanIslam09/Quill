package dev.quill.engine.indexer.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteRepositoryValidatorAndSecurityTest {

    private final RemoteRepositoryValidator strictValidator = new RemoteRepositoryValidator();

    @Test
    void shouldAcceptValidHttpsUrlAndRejectUnsafeUrls() {
        var valid = strictValidator.validateRemoteUri("https://github.com/acme/orders-core.git");
        assertEquals("https", valid.getScheme());

        assertInvalidUrl("file:///tmp/repo");
        assertInvalidUrl("/var/lib/git/repo");
        assertInvalidUrl("C:\\repos\\secret");
        assertInvalidUrl("\\\\server\\share\\repo");
        assertInvalidUrl("http://github.com/acme/repo.git");
        assertInvalidUrl("ssh://git@github.com/acme/repo.git");
        assertInvalidUrl("https://user:secret-token@github.com/acme/repo.git");
        assertInvalidUrl("https://localhost/acme/repo.git");
        assertInvalidUrl("https://127.0.0.1/acme/repo.git");
        assertInvalidUrl("https://[::1]/acme/repo.git");
        assertInvalidUrl("https://169.254.169.254/latest/meta-data/");
        assertInvalidUrl("https://10.0.0.5/acme/repo.git");
        assertInvalidUrl("https://172.16.0.10/acme/repo.git");
        assertInvalidUrl("https://192.168.1.50/acme/repo.git");
        assertInvalidUrl("https://100.64.0.1/acme/repo.git");
        assertInvalidUrl("https://[fc00::1]/acme/repo.git");
    }

    @Test
    void shouldRejectMalformedRepositoryKeysAndPathTraversal(@TempDir Path tempDir) throws Exception {
        assertEquals(FailureKind.PATH_SECURITY_VIOLATION, assertThrows(RepositoryIngestionException.class,
                () -> strictValidator.validateRepositoryKey("../etc")).getFailureKind());
        assertEquals(FailureKind.PATH_SECURITY_VIOLATION, assertThrows(RepositoryIngestionException.class,
                () -> strictValidator.validateRepositoryKey("acme/repo")).getFailureKind());

        var guard = new WorkspacePathGuard(tempDir);
        assertThrows(RepositoryIngestionException.class, () -> guard.resolveContainedPath("..", "escape"));
        assertThrows(RepositoryIngestionException.class, () -> guard.assertStrictlyInsideRoot(tempDir));

        Path safeChild = guard.resolveContainedPath("repositories", "repo-1");
        Files.createDirectories(safeChild);
        Files.writeString(safeChild.resolve("Sample.java"), "class Sample {}");
        guard.deleteRecursivelyWithinRoot(safeChild);
        assertFalse(Files.exists(safeChild));
        assertTrue(Files.exists(tempDir));
    }

    @Test
    void shouldMaskCredentialsInToString() {
        var creds = new GitCredentials("x-access-token", "ghs_super_secret_token_12345");
        String rendered = creds.toString();
        assertFalse(rendered.contains("ghs_super_secret_token_12345"));
        assertTrue(rendered.contains("***"));
    }

    private void assertInvalidUrl(String raw) {
        var ex = assertThrows(RepositoryIngestionException.class, () -> strictValidator.validateRemoteUri(raw));
        assertEquals(FailureKind.INVALID_REMOTE_URL, ex.getFailureKind());
        assertFalse(ex.isRetryable());
    }
}
