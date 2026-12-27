package com.marketai.market;
import com.marketai.domain.MarketTick;
public interface MarketTickHandler { void onTick(MarketTick tick); /** Whole-day average price, all waiting buy and sell orders, and yesterday's close. */ default void onBook(String key,double average,double buyers,double sellers,double previousClose) {} default void onGreeks(String key,double theta,double gamma,double vega) {} }
