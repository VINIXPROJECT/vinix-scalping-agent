package com.marketai.crew;

import org.junit.jupiter.api.Test;

class AgentIntelligenceTest {
    @Test void matchedOpportunities(){AgentIntelligenceChecks.pairs();}
    @Test void riskConstrainedStudy(){AgentIntelligenceChecks.portfolio();}
    @Test void postTradeEvidence(){AgentIntelligenceChecks.review();}
    @Test void observerPreservesBaseline(){AgentIntelligenceChecks.observer();}
    @Test void persistenceAndDeduplication(){AgentIntelligenceChecks.persistence();}
}
