package dev.quill.engine.indexer.git;

/**
 * Masked Git credential container. Never exposes secret tokens via {@code toString()}.
 *
 * @param username credential username (e.g. {@code x-access-token})
 * @param token    short-lived installation or access token
 */
public record GitCredentials(String username, String token) {

    public GitCredentials {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token must not be blank");
        }
    }

    @Override
    public String toString() {
        return "GitCredentials[username=" + username + ", token=***]";
    }
}
