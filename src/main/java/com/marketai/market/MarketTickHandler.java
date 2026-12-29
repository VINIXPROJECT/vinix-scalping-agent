package com.marketai.market;
import com.marketai.domain.MarketTick;
public interface MarketTickHandler { void onTick(MarketTick tick); /** Whole-day average price, all waiting buy and sell orders, and yesterday's close. */ default void onBook(String key,double average,double buyers,double sellers,double previousClose) {} /** The price line itself went up or down. */ default void onLine(boolean up,String why) {} /** All waiting orders that were sent, best first. */ default void onLadder(String key,Ladder ladder) {} default void onGreeks(String key,double theta,double gamma,double vega) {} }
