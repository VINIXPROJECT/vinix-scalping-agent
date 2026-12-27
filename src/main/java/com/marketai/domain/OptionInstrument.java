package com.marketai.domain;
import java.time.*;
import java.math.BigDecimal;
public record OptionInstrument(String instrumentKey,String underlying,String tradingSymbol,BigDecimal strikePrice,LocalDate expiryDate,String optionType,int lotSize,Double underlyingPrice,String source,BigDecimal tickSize) {
 public OptionInstrument(String instrumentKey,String underlying,String tradingSymbol,BigDecimal strikePrice,LocalDate expiryDate,String optionType,int lotSize,Double underlyingPrice,String source){this(instrumentKey,underlying,tradingSymbol,strikePrice,expiryDate,optionType,lotSize,underlyingPrice,source,null); }
 public static OptionInstrument simulated(String alias,LocalDate day){
  boolean bank=alias.startsWith("BANK"); String u=bank?"BANKNIFTY":"NIFTY"; String type=alias.endsWith("CE")?"CE":"PE";
  double spot=bank?60000:26000; int strike=(int)spot; int lot=bank?30:65;
  LocalDate expiry=day.plusDays(7); // synthetic, not exchange calendar
  return new OptionInstrument("SIM|"+u+"|"+expiry+"|"+strike+"|"+type,u,u+" "+strike+" "+type+" "+expiry,BigDecimal.valueOf(strike),expiry,type,lot,spot,"SIMULATION");
 }
 public static OptionInstrument live(OptionContract c,Double spot){return new OptionInstrument(c.instrumentKey(),c.underlying(),c.tradingSymbol(),c.strikePrice(),c.expiry(),c.optionType(),c.lotSize(),spot,"LIVE_RESEARCH_ONLY",c.tickSize());}
}
