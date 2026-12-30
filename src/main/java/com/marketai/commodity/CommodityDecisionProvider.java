package com.marketai.commodity;

/** Routing is deliberately separate from strategy generation and execution authority. */
interface CommodityDecisionProvider {
    boolean localMain(); boolean remote(); boolean remoteResearch();
    static CommodityDecisionProvider of(CommodityProviderState.Mode mode){return switch(mode){case OWN->new LocalCommodityDecisionProvider();case CLAUDE->new ClaudeCommodityDecisionProvider();case HYBRID->new LocalCommodityDecisionProvider();};}
}
final class LocalCommodityDecisionProvider implements CommodityDecisionProvider {
    public boolean localMain(){return true;} public boolean remote(){return false;} public boolean remoteResearch(){return false;}
}
final class ClaudeCommodityDecisionProvider implements CommodityDecisionProvider {
    public boolean localMain(){return false;} public boolean remote(){return true;} public boolean remoteResearch(){return false;}
}
final class HybridCommodityDecisionProvider implements CommodityDecisionProvider {
    public boolean localMain(){return true;} public boolean remote(){return false;} public boolean remoteResearch(){return false;}
}
