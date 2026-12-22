package dev.quill.backend.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.quill.backend.AbstractPostgresIntegrationTest;
import dev.quill.backend.api.dto.PagedResponse;
import dev.quill.backend.api.dto.PullRequestDetailDto;
import dev.quill.backend.api.dto.PullRequestDetailDto.ReviewFindingInfo;
import dev.quill.backend.api.dto.PullRequestSummaryDto;
import dev.quill.backend.common.ResourceNotFoundException;
import dev.quill.backend.persistence.jdbc.PullRequestReadJdbcRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class PullRequestReadJdbcRepositoryIT extends AbstractPostgresIntegrationTest {

    private static final AtomicLong GITHUB_IDS = new AtomicLong(900_000L);

    @Autowired
    private PullRequestReadJdbcRepository pullRequestReadJdbcRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldReturnEmptyFindingsForPullRequestWithoutFindings() {
        TestPullRequestFixture fixture = createPullRequestFixture(401, "No findings PR");

        PullRequestDetailDto detail = pullRequestReadJdbcRepository.getPullRequestDetail(fixture.pullRequestId());

        assertThat(detail.pullRequest().id()).isEqualTo(fixture.pullRequestId());
        assertThat(detail.pullRequest().findingsCount()).isZero();
        assertThat(detail.pullRequest().latestAnalysisStatus()).isEqualTo("COMPLETED");
        assertThat(detail.revision()).isNotNull();
        assertThat(detail.revision().id()).isEqualTo(fixture.latestRevisionId());
        assertThat(detail.analysisJob()).isNotNull();
        assertThat(detail.analysisJob().id()).isEqualTo(fixture.analysisJobId());
        assertThat(detail.repositorySnapshot()).isNotNull();
        assertThat(detail.repositorySnapshot().repositoryVersionId()).isEqualTo(fixture.versionId());
        assertThat(detail.findings()).isEmpty();
    }

    @Test
    void shouldLoadSingleFindingMappingBodyToExplanationWithoutFilesRow() {
        TestPullRequestFixture fixture = createPullRequestFixture(402, "Single finding PR");

        UUID findingId = insertFinding(
                fixture.repositoryId(),
                fixture.latestRevisionId(),
                fixture.analysisJobId(),
                fixture.versionId(),
                "DETERMINISTIC",
                "HIGH",
                "SIGNATURE_BREAK",
                "src/main/java/com/acme/OrderService.java",
                42,
                55,
                0.92d,
                "Signature changed for processOrder",
                "Existing caller CheckoutController still invokes the 2-argument signature.",
                "Add a delegating overload or update CheckoutController line 88.",
                Instant.parse("2026-01-10T10:00:00Z"));

        PullRequestDetailDto detail = pullRequestReadJdbcRepository.getPullRequestDetail(fixture.pullRequestId());

        assertThat(detail.pullRequest().findingsCount()).isEqualTo(1L);
        assertThat(detail.findings()).hasSize(1);
        ReviewFindingInfo finding = detail.findings().get(0);
        assertThat(finding.id()).isEqualTo(findingId);
        assertThat(finding.severity()).isEqualTo("HIGH");
        assertThat(finding.source()).isEqualTo("DETERMINISTIC");
        assertThat(finding.category()).isEqualTo("SIGNATURE_BREAK");
        assertThat(finding.filePath()).isEqualTo("src/main/java/com/acme/OrderService.java");
        assertThat(finding.startLine()).isEqualTo(42);
        assertThat(finding.endLine()).isEqualTo(55);
        assertThat(finding.title()).isEqualTo("Signature changed for processOrder");
        assertThat(finding.explanation())
                .isEqualTo("Existing caller CheckoutController still invokes the 2-argument signature.");
        assertThat(finding.suggestedFix())
                .isEqualTo("Add a delegating overload or update CheckoutController line 88.");
        assertThat(finding.confidence()).isCloseTo(0.92d, org.assertj.core.data.Offset.offset(0.001d));
    }

    @Test
    void shouldOrderMultipleFindingsAndIsolateByLatestRevision() {
        TestPullRequestFixture fixture = createPullRequestFixture(403, "Multi revision PR");
        UUID newerRevisionId = createAdditionalRevision(fixture, 2, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        UUID newerJobId = createAnalysisJob(fixture.repositoryId(), newerRevisionId, fixture.versionId());

        // Advance PR latest_revision_id to revision 2 so revision 1 findings belong to an older revision
        UUID staleRev = fixture.latestRevisionId();
        insertFinding(
                fixture.repositoryId(),
                staleRev,
                fixture.analysisJobId(),
                fixture.versionId(),
                "AI_REASONING",
                "LOW",
                "STALE_REVISION",
                "src/OldFile.java",
                1,
                3,
                0.40d,
                "Old revision finding",
                "Should not leak into latest revision detail",
                null,
                Instant.parse("2026-01-10T09:00:00Z"));

        jdbcTemplate.update(
                "UPDATE pull_requests SET latest_revision_id = ? WHERE id = ?",
                newerRevisionId, fixture.pullRequestId());

        UUID secondFindingId = insertFinding(
                fixture.repositoryId(),
                newerRevisionId,
                newerJobId,
                fixture.versionId(),
                "AI_REASONING",
                "MEDIUM",
                "NULL_SAFETY",
                "src/main/java/com/acme/PaymentClient.java",
                15,
                21,
                0.75d,
                "Second chronological finding",
                "Explanation for payment client null handling.",
                null,
                Instant.parse("2026-01-10T10:05:00Z"));

        UUID firstFindingId = insertFinding(
                fixture.repositoryId(),
                newerRevisionId,
                newerJobId,
                fixture.versionId(),
                "DETERMINISTIC",
                "CRITICAL",
                "MISSING_TESTS",
                "src/main/java/com/acme/BillingEngine.java",
                100,
                118,
                1.0d,
                "First chronological finding",
                "No unit tests execute BillingEngine#reconcile.",
                "Add BillingEngineTest covering partial refunds.",
                Instant.parse("2026-01-10T10:01:00Z"));

        PullRequestDetailDto detail = pullRequestReadJdbcRepository.getPullRequestDetail(fixture.pullRequestId());

        assertThat(detail.revision()).isNotNull();
        assertThat(detail.revision().id()).isEqualTo(newerRevisionId);
        assertThat(detail.findings()).extracting(ReviewFindingInfo::id)
                .containsExactly(firstFindingId, secondFindingId);
        assertThat(detail.findings().get(1).suggestedFix()).isNull();
        assertThat(detail.findings().get(1).explanation())
                .isEqualTo("Explanation for payment client null handling.");
        assertThat(detail.pullRequest().findingsCount()).isEqualTo(2L);

        PagedResponse<PullRequestSummaryDto> page = pullRequestReadJdbcRepository.listPullRequests(0, 50);
        assertThat(page.items())
                .filteredOn(item -> item.id().equals(fixture.pullRequestId()))
                .singleElement()
                .satisfies(summary -> assertThat(summary.findingsCount()).isEqualTo(2L));
    }

    @Test
    void shouldThrowResourceNotFoundWhenPullRequestDoesNotExist() {
        UUID missingId = UUID.randomUUID();
        assertThatThrownBy(() -> pullRequestReadJdbcRepository.getPullRequestDetail(missingId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(missingId.toString());
    }

    private TestPullRequestFixture createPullRequestFixture(int prNumber, String title) {
        long suffix = GITHUB_IDS.incrementAndGet();
        UUID installationId = jdbcTemplate.queryForObject(
                """
                INSERT INTO github_installations (github_installation_id, account_login, account_type, status)
                VALUES (?, ?, 'USER', 'ACTIVE')
                RETURNING id
                """,
                UUID.class,
                suffix, "acct-" + suffix);

        UUID repositoryId = jdbcTemplate.queryForObject(
                """
                INSERT INTO repositories (
                    installation_id, github_repo_id, owner, name, full_name, default_branch, is_private, status
                )
                VALUES (?, ?, 'acme', ?, ?, 'main', false, 'ACTIVE')
                RETURNING id
                """,
                UUID.class,
                installationId, suffix, "repo-" + suffix, "acme/repo-" + suffix);

        String headSha = String.format("%040x", suffix);
        UUID versionId = jdbcTemplate.queryForObject(
                """
                INSERT INTO repository_versions (repository_id, commit_sha, index_status)
                VALUES (?, ?, 'READY')
                RETURNING id
                """,
                UUID.class,
                repositoryId, headSha);

        UUID pullRequestId = jdbcTemplate.queryForObject(
                """
                INSERT INTO pull_requests (
                    repository_id, github_pr_number, title, author, base_branch, head_branch, state
                )
                VALUES (?, ?, ?, 'alice', 'main', 'feature/pr-test', 'OPEN')
                RETURNING id
                """,
                UUID.class,
                repositoryId, prNumber, title);

        UUID revisionId = createAdditionalRevision(
                new TestPullRequestFixture(repositoryId, versionId, pullRequestId, null, null),
                1,
                headSha);

        jdbcTemplate.update(
                "UPDATE pull_requests SET latest_revision_id = ? WHERE id = ?",
                revisionId, pullRequestId);

        UUID jobId = createAnalysisJob(repositoryId, revisionId, versionId);
        return new TestPullRequestFixture(repositoryId, versionId, pullRequestId, revisionId, jobId);
    }

    private UUID createAdditionalRevision(TestPullRequestFixture fixture, int revisionNumber, String headSha) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO pull_request_revisions (pull_request_id, repository_id, revision_number, base_sha, head_sha)
                VALUES (?, ?, ?, '0000000000000000000000000000000000000001', ?)
                RETURNING id
                """,
                UUID.class,
                fixture.pullRequestId(), fixture.repositoryId(), revisionNumber, headSha);
    }

    private UUID createAnalysisJob(UUID repositoryId, UUID revisionId, UUID versionId) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO analysis_jobs (
                    repository_id, pull_request_revision_id, repository_version_id,
                    job_type, target_sha, idempotency_key, status
                )
                VALUES (?, ?, ?, 'ANALYZE_PR', '0000000000000000000000000000000000000002', ?, 'COMPLETED')
                RETURNING id
                """,
                UUID.class,
                repositoryId, revisionId, versionId, "idem-" + UUID.randomUUID());
    }

    private UUID insertFinding(
            UUID repositoryId,
            UUID revisionId,
            UUID jobId,
            UUID versionId,
            String source,
            String severity,
            String category,
            String filePath,
            int startLine,
            int endLine,
            double confidence,
            String title,
            String body,
            String suggestedFix,
            Instant createdAt) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO review_findings (
                    repository_id, pull_request_revision_id, analysis_job_id,
                    analyzed_repository_version_id, source, severity, category,
                    file_path, start_line, end_line, confidence, title, body,
                    suggested_fix, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """,
                UUID.class,
                repositoryId,
                revisionId,
                jobId,
                versionId,
                source,
                severity,
                category,
                filePath,
                startLine,
                endLine,
                confidence,
                title,
                body,
                suggestedFix,
                Timestamp.from(createdAt));
    }

    private record TestPullRequestFixture(
            UUID repositoryId,
            UUID versionId,
            UUID pullRequestId,
            UUID latestRevisionId,
            UUID analysisJobId) {
    }
}
