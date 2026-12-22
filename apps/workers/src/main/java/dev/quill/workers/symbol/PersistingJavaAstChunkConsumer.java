package dev.quill.workers.symbol;

import dev.quill.engine.indexer.ast.BatchFileOutcome;
import dev.quill.engine.indexer.ast.BatchFileResult;
import dev.quill.engine.indexer.ast.BatchJavaParseResult;
import dev.quill.engine.indexer.ast.JavaAstChunkConsumer;
import dev.quill.engine.indexer.ast.JavaAstExtractionContext;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper;
import dev.quill.engine.indexer.symbol.AstToSemanticSymbolMapper.MappingResult;
import dev.quill.engine.indexer.symbol.SemanticSymbol;
import dev.quill.workers.persistence.WorkerFileInventoryRepository.VersionFencingContext;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository;
import dev.quill.workers.persistence.WorkerSymbolPersistenceRepository.PersistenceStats;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Phase 2D {@link JavaAstChunkConsumer} that maps extracted Java AST chunks to deterministic
 * {@link SemanticSymbol}s and persists them transactionally into PostgreSQL.
 */
@Component
public class PersistingJavaAstChunkConsumer implements JavaAstChunkConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(PersistingJavaAstChunkConsumer.class);

    private final AstToSemanticSymbolMapper mapper;
    private final WorkerSymbolPersistenceRepository persistenceRepository;
    private final MeterRegistry meterRegistry;

    public PersistingJavaAstChunkConsumer(
            AstToSemanticSymbolMapper mapper,
            WorkerSymbolPersistenceRepository persistenceRepository,
            MeterRegistry meterRegistry) {
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
        this.persistenceRepository = Objects.requireNonNull(
                persistenceRepository, "persistenceRepository must not be null");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
    }

    @Override
    public void accept(JavaAstExtractionContext context, BatchJavaParseResult batchResult) {
        throw new UnsupportedOperationException(
                "Worker AST symbol persistence requires an explicit VersionFencingContext");
    }

    public void accept(
            JavaAstExtractionContext context,
            BatchJavaParseResult batchResult,
            VersionFencingContext fencing) {
        Objects.requireNonNull(context, "context must not be null");
        Objects.requireNonNull(batchResult, "batchResult must not be null");
        Objects.requireNonNull(fencing, "fencing must not be null");

        Timer.Sample timerSample = Timer.start(meterRegistry);
        Map<String, List<SemanticSymbol>> symbolsByFile = new LinkedHashMap<>();
        Set<String> clearedPaths = new HashSet<>();
        int extractedCount = 0;
        int conflictCount = 0;
        int mappingFailures = 0;

        for (BatchFileResult r : batchResult.results()) {
            if ((r.outcome() == BatchFileOutcome.PARSED || r.outcome() == BatchFileOutcome.PARSED_WITH_ERRORS)
                    && r.parsedFile() != null) {
                try {
                    MappingResult mapped = mapper.map(r.parsedFile());
                    conflictCount += mapped.duplicateIdentityConflicts();
                    if (mapped.symbols().isEmpty()) {
                        clearedPaths.add(r.filePath());
                    } else {
                        symbolsByFile.put(r.filePath(), mapped.symbols());
                        extractedCount += mapped.symbols().size();
                    }
                } catch (RuntimeException ex) {
                    mappingFailures++;
                    meterRegistry.counter("quill.symbol.mapping.failures").increment();
                    LOG.warn("Symbol mapping failed for filePath={} error={}",
                            r.filePath(), ex.getClass().getSimpleName());
                    clearedPaths.add(r.filePath());
                }
            } else {
                // Failed, timed-out, cancelled, or resource-limited files must not leave stale symbols
                clearedPaths.add(r.filePath());
            }
        }

        if (extractedCount > 0) {
            meterRegistry.counter("quill.symbol.extracted").increment(extractedCount);
        }
        if (conflictCount > 0) {
            meterRegistry.counter("quill.symbol.identity.conflicts").increment(conflictCount);
        }

        PersistenceStats stats = persistenceRepository.persistChunkSymbols(
                context.repositoryVersionId(), symbolsByFile, clearedPaths, fencing);

        if (stats.symbolsPersisted() > 0) {
            meterRegistry.counter("quill.symbol.persisted").increment(stats.symbolsPersisted());
        }
        timerSample.stop(meterRegistry.timer("quill.symbol.persistence.duration"));

        LOG.debug("Persisted chunk symbols versionId={} chunk={}/{} extracted={} persisted={} deleted={} conflicts={}",
                context.repositoryVersionId(), context.chunkIndex() + 1, context.totalChunks(),
                extractedCount, stats.symbolsPersisted(), stats.staleSymbolsDeleted(), conflictCount);
    }
}
