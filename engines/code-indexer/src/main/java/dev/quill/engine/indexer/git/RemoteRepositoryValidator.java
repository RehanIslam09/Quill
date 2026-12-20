package dev.quill.engine.indexer.git;

import dev.quill.engine.indexer.git.RepositoryIngestionException.FailureKind;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Validates repository identifiers and remote Git URIs against strict security rules.
 * By default, only HTTPS URIs without embedded credentials are permitted.
 */
public class RemoteRepositoryValidator {

    private static final Pattern SAFE_REPO_KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final Pattern SAFE_SHA_PATTERN = Pattern.compile("^[0-9a-fA-F]{40}$");

    private final boolean allowLocalFileUrlsForTesting;

    public RemoteRepositoryValidator() {
        this(false);
    }

    /**
     * Package/test constructor allowing {@code file://} URIs strictly for deterministic local Git tests.
     */
    public RemoteRepositoryValidator(boolean allowLocalFileUrlsForTesting) {
        this.allowLocalFileUrlsForTesting = allowLocalFileUrlsForTesting;
    }

    public String validateRepositoryKey(String repositoryKey) {
        if (repositoryKey == null || !SAFE_REPO_KEY_PATTERN.matcher(repositoryKey).matches()) {
            throw new RepositoryIngestionException(
                    FailureKind.PATH_SECURITY_VIOLATION,
                    "Malformed repository identifier");
        }
        return repositoryKey;
    }

    public String validateCommitSha(String commitSha) {
        if (commitSha == null || !SAFE_SHA_PATTERN.matcher(commitSha).matches()) {
            throw new RepositoryIngestionException(
                    FailureKind.REVISION_NOT_FOUND,
                    "Invalid commit SHA format; expected 40-character hex SHA");
        }
        return commitSha.toLowerCase(Locale.ROOT);
    }

    public URI validateRemoteUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Remote repository URL must not be blank");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || trimmed.matches("^[a-zA-Z]:[/\\\\].*")) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Local filesystem paths are not permitted as remote repository URLs");
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Malformed remote repository URL",
                    ex);
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Remote repository URL must specify a scheme");
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);

        if ("file".equals(lowerScheme)) {
            if (!allowLocalFileUrlsForTesting) {
                throw new RepositoryIngestionException(
                        FailureKind.INVALID_REMOTE_URL,
                        "file:// URLs are prohibited");
            }
            return uri;
        }

        if (!"https".equals(lowerScheme)) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Unsupported remote URL scheme: " + lowerScheme);
        }

        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isBlank()) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Embedded credentials in remote repository URLs are prohibited");
        }

        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Remote repository URL must specify a valid host");
        }

        validateHostNotProhibited(uri.getHost());

        return uri;
    }

    private void validateHostNotProhibited(String host) {
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost)
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")) {
            throw new RepositoryIngestionException(
                    FailureKind.INVALID_REMOTE_URL,
                    "Prohibited internal or loopback host in remote URL");
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException ex) {
            throw new RepositoryIngestionException(
                    FailureKind.TRANSIENT_NETWORK_ERROR,
                    "Unable to resolve remote repository host",
                    ex);
        }

        for (InetAddress addr : addresses) {
            if (isProhibitedAddress(addr)) {
                throw new RepositoryIngestionException(
                        FailureKind.INVALID_REMOTE_URL,
                        "Remote repository host resolves to a prohibited private, loopback, or link-local address");
            }
        }
    }

    private static boolean isProhibitedAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 100.64.0.0/10 (CGNAT) and 169.254.0.0/16 (link-local / cloud metadata)
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            if (b0 == 0) {
                return true;
            }
        } else if (raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            // fc00::/7 (Unique Local IPv6)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }
}
