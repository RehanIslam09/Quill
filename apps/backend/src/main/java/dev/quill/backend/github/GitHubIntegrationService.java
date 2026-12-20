package dev.quill.backend.github;

import dev.quill.backend.common.ResourceNotFoundException;
import dev.quill.backend.github.GitHubAppClient.GitHubInstallationInfo;
import dev.quill.backend.github.GitHubAppClient.GitHubRepoInfo;
import dev.quill.backend.webhook.RedisJobNotifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates verified GitHub App installations, repository discovery/selection,
 * and initial {@code INDEX_REPOSITORY} job scheduling.
 */
@Service
public class GitHubIntegrationService {

    public record InstallationSummary(
            UUID id,
            long githubInstallationId,
            String accountLogin,
            String accountType,
            String status) {
    }

    public record GitHubStatusResponse(
            boolean configured,
            String appSlug,
            List<String> missingConfiguration,
            List<InstallationSummary> installations) {
    }

    public record AvailableRepository(
            long githubRepoId,
            String owner,
            String name,
            String fullName,
            String defaultBranch,
            String primaryLanguage,
            boolean isPrivate,
            boolean connected) {
    }

    public record SelectRepositoriesResponse(
            int repositoriesConnected,
            int indexingJobsCreated,
            List<UUID> repositoryIds) {
    }

    private final GitHubAppClient gitHubAppClient;
    private final JdbcTemplate jdbcTemplate;
    private final RedisJobNotifier redisJobNotifier;

    public GitHubIntegrationService(
            GitHubAppClient gitHubAppClient,
            JdbcTemplate jdbcTemplate,
            RedisJobNotifier redisJobNotifier) {
        this.gitHubAppClient = Objects.requireNonNull(gitHubAppClient, "gitHubAppClient must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.redisJobNotifier = Objects.requireNonNull(redisJobNotifier, "redisJobNotifier must not be null");
    }

    @Transactional(readOnly = true)
    public GitHubStatusResponse getStatus() {
        List<InstallationSummary> installations = jdbcTemplate.query("""
                SELECT id, github_installation_id, account_login, account_type, status
                FROM github_installations
                WHERE status <> 'DELETED'
                ORDER BY created_at DESC
                """,
                (rs, rowNum) -> new InstallationSummary(
                        rs.getObject("id", UUID.class),
                        rs.getLong("github_installation_id"),
                        rs.getString("account_login"),
                        rs.getString("account_type"),
                        rs.getString("status")));
        return new GitHubStatusResponse(
                gitHubAppClient.isConfigured(),
                gitHubAppClient.getAppSlug().isEmpty() ? null : gitHubAppClient.getAppSlug(),
                gitHubAppClient.missingConfiguration(),
                installations);
    }

    public String createInstallUrl() {
        return gitHubAppClient.buildInstallUrl();
    }

    @Transactional
    public String handleCallback(long installationId, String setupAction, String state) {
        if (!gitHubAppClient.verifySignedState(state)) {
            throw new IllegalArgumentException("Invalid or expired GitHub installation state token");
        }
        GitHubInstallationInfo info = gitHubAppClient.fetchInstallation(installationId);
        jdbcTemplate.update("""
                INSERT INTO github_installations (github_installation_id, account_login, account_type, status)
                VALUES (?, ?, ?, 'ACTIVE')
                ON CONFLICT (github_installation_id) DO UPDATE
                SET account_login = EXCLUDED.account_login,
                    account_type = EXCLUDED.account_type,
                    status = 'ACTIVE',
                    updated_at = now()
                """,
                info.githubInstallationId(), info.accountLogin(), info.accountType());
        return gitHubAppClient.getFrontendBaseUrl()
                + "/connect?installation_id=" + info.githubInstallationId()
                + (setupAction != null ? "&setup_action=" + setupAction : "");
    }

    @Transactional(readOnly = true)
    public List<AvailableRepository> listInstallationRepositories(long githubInstallationId) {
        requireActiveInstallationId(githubInstallationId);
        List<GitHubRepoInfo> remoteRepos = gitHubAppClient.listInstallationRepositories(githubInstallationId);

        Set<Long> connectedIds = new HashSet<>(jdbcTemplate.queryForList(
                "SELECT github_repo_id FROM repositories WHERE status <> 'PENDING_DELETE'",
                Long.class));

        return remoteRepos.stream()
                .map(r -> new AvailableRepository(
                        r.githubRepoId(),
                        r.owner(),
                        r.name(),
                        r.fullName(),
                        r.defaultBranch(),
                        r.primaryLanguage(),
                        r.isPrivate(),
                        connectedIds.contains(r.githubRepoId())))
                .toList();
    }

    @Transactional
    public SelectRepositoriesResponse selectRepositories(
            long githubInstallationId,
            List<Long> requestedRepoIds) {
        if (requestedRepoIds == null || requestedRepoIds.isEmpty()) {
            throw new IllegalArgumentException("At least one repository ID must be selected");
        }
        UUID internalInstallationId = requireActiveInstallationId(githubInstallationId);
        List<GitHubRepoInfo> accessibleRepos = gitHubAppClient.listInstallationRepositories(githubInstallationId);
        Map<Long, GitHubRepoInfo> accessibleById = new HashMap<>();
        for (GitHubRepoInfo r : accessibleRepos) {
            accessibleById.put(r.githubRepoId(), r);
        }

        List<UUID> persistedIds = new ArrayList<>();
        List<UUID> createdJobIds = new ArrayList<>();

        for (Long ghRepoId : requestedRepoIds) {
            GitHubRepoInfo repo = accessibleById.get(ghRepoId);
            if (repo == null) {
                throw new IllegalArgumentException(
                        "Repository " + ghRepoId + " is not accessible to installation " + githubInstallationId);
            }

            UUID repoId = jdbcTemplate.queryForObject("""
                    INSERT INTO repositories (
                        installation_id, github_repo_id, owner, name, full_name,
                        default_branch, primary_language, is_private, status
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE')
                    ON CONFLICT (github_repo_id) DO UPDATE
                    SET installation_id = EXCLUDED.installation_id,
                        owner = EXCLUDED.owner,
                        name = EXCLUDED.name,
                        full_name = EXCLUDED.full_name,
                        default_branch = EXCLUDED.default_branch,
                        primary_language = EXCLUDED.primary_language,
                        is_private = EXCLUDED.is_private,
                        status = 'ACTIVE',
                        updated_at = now()
                    RETURNING id
                    """,
                    UUID.class,
                    internalInstallationId,
                    repo.githubRepoId(),
                    repo.owner(),
                    repo.name(),
                    repo.fullName(),
                    repo.defaultBranch(),
                    repo.primaryLanguage(),
                    repo.isPrivate());
            persistedIds.add(repoId);

            String headSha = gitHubAppClient.fetchBranchHeadSha(
                    githubInstallationId, repo.fullName(), repo.defaultBranch());
            if (headSha != null && !headSha.isBlank()) {
                UUID versionId = jdbcTemplate.queryForObject("""
                        INSERT INTO repository_versions (repository_id, commit_sha, index_status)
                        VALUES (?, ?, 'PENDING')
                        ON CONFLICT (repository_id, commit_sha) DO UPDATE
                        SET commit_sha = EXCLUDED.commit_sha
                        RETURNING id
                        """,
                        UUID.class, repoId, headSha);
                String idempotencyKey = "index:" + repoId + ":" + headSha;
                List<UUID> inserted = jdbcTemplate.query("""
                        INSERT INTO analysis_jobs (
                            repository_id, repository_version_id, job_type,
                            target_sha, idempotency_key, status
                        )
                        VALUES (?, ?, 'INDEX_REPOSITORY', ?, ?, 'PENDING')
                        ON CONFLICT DO NOTHING
                        RETURNING id
                        """,
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        repoId, versionId, headSha, idempotencyKey);
                if (!inserted.isEmpty()) {
                    createdJobIds.add(inserted.get(0));
                }
            }
        }

        for (UUID jobId : createdJobIds) {
            redisJobNotifier.notifyAfterCommit(jobId);
        }

        return new SelectRepositoriesResponse(persistedIds.size(), createdJobIds.size(), persistedIds);
    }

    private UUID requireActiveInstallationId(long githubInstallationId) {
        List<UUID> ids = jdbcTemplate.query("""
                SELECT id FROM github_installations
                WHERE github_installation_id = ? AND status = 'ACTIVE'
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                githubInstallationId);
        if (ids.isEmpty()) {
            throw new ResourceNotFoundException(
                    "Active GitHub installation not found: " + githubInstallationId);
        }
        return ids.get(0);
    }
}
