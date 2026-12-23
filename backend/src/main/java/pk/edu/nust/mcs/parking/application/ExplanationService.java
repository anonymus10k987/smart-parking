package pk.edu.nust.mcs.parking.application;

import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pk.edu.nust.mcs.parking.domain.error.ResourceNotFoundException;
import pk.edu.nust.mcs.parking.infrastructure.persistence.DecisionEventEntity;
import pk.edu.nust.mcs.parking.infrastructure.persistence.DecisionEventRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Records and retrieves explainable decision trails powering the Live Monitor "Why?" panel.
 */
@Service
public class ExplanationService {

    private final DecisionEventRepository events;
    private final ObjectMapper objectMapper;
    private ApplicationEventPublisher applicationEventPublisher;

    public ExplanationService(DecisionEventRepository events, ObjectMapper objectMapper) {
        this.events = events;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.applicationEventPublisher = applicationEventPublisher;
    }

    public record RawReadView(
            String clip,
            long tMs,
            String raw,
            String normalised,
            double confidence,
            String cropUrl) {
    }

    public record PlateVotingView(
            String electedPlate,
            double averageConfidence,
            boolean accepted) {
    }

    public record FuzzyMatchView(
            String readPlate,
            String matchedPlate,
            int editDistance,
            List<String> candidates) {
        public FuzzyMatchView {
            candidates = candidates != null ? List.copyOf(candidates) : List.of();
        }
    }

    public record ReidCandidateView(long sessionId, String plate, double cosineScore) {
    }

    public record ReidDecisionView(
            String outcome,
            Long selectedSessionId,
            Double selectedScore,
            List<ReidCandidateView> candidates) {
        public ReidDecisionView {
            candidates = candidates != null ? List.copyOf(candidates) : List.of();
        }
    }

    public record ExplanationDetails(
            List<RawReadView> rawReads,
            PlateVotingView plateVoting,
            FuzzyMatchView fuzzyMatch,
            ReidDecisionView reidDecision) {
        public ExplanationDetails {
            rawReads = rawReads != null ? List.copyOf(rawReads) : List.of();
        }

        public static ExplanationDetails empty() {
            return new ExplanationDetails(List.of(), null, null, null);
        }
    }

    public record ExplanationView(
            long eventId,
            String eventType,
            Instant occurredAt,
            long lotId,
            Long sessionId,
            String summary,
            String ruleApplied,
            List<RawReadView> rawReads,
            PlateVotingView plateVoting,
            FuzzyMatchView fuzzyMatch,
            ReidDecisionView reidDecision) {
    }

    @Transactional
    public DecisionEventEntity recordDecision(
            long lotId,
            Long sessionId,
            String eventType,
            String summary,
            String ruleApplied,
            ExplanationDetails details,
            Instant occurredAt) {
        ExplanationDetails safeDetails = details != null ? details : ExplanationDetails.empty();
        String json;
        try {
            json = objectMapper.writeValueAsString(safeDetails);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Failed to serialize decision event details", ex);
        }
        DecisionEventEntity saved = events.save(new DecisionEventEntity(
                lotId,
                sessionId,
                eventType,
                truncate(summary, 500),
                truncate(ruleApplied, 160),
                json,
                occurredAt
        ));
        if (applicationEventPublisher != null) {
            applicationEventPublisher.publishEvent(saved);
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public ExplanationView getExplanation(long eventId) {
        DecisionEventEntity entity = events.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Decision event not found: " + eventId));
        ExplanationDetails details = deserialize(entity.getDetailsJson());
        return new ExplanationView(
                entity.getId(),
                entity.getEventType(),
                entity.getOccurredAt(),
                entity.getLotId(),
                entity.getSessionId(),
                entity.getSummary(),
                entity.getRuleApplied(),
                details.rawReads(),
                details.plateVoting(),
                details.fuzzyMatch(),
                details.reidDecision()
        );
    }

    @Transactional(readOnly = true)
    public List<DecisionEventEntity> recentLotEvents(long lotId) {
        return events.findTop50ByLotIdOrderByOccurredAtDescIdDesc(lotId);
    }

    private ExplanationDetails deserialize(String detailsJson) {
        if (detailsJson == null || detailsJson.isBlank()) {
            return ExplanationDetails.empty();
        }
        try {
            ExplanationDetails parsed = objectMapper.readValue(detailsJson, ExplanationDetails.class);
            return parsed != null ? parsed : ExplanationDetails.empty();
        } catch (RuntimeException ex) {
            return ExplanationDetails.empty();
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
