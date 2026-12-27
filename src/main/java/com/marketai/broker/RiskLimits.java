package com.marketai.broker;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
@Component public record RiskLimits(double capital,double risk,double loss,int trades) {
 public RiskLimits(@Value("${MARKETAI_CAPITAL:5000}") double capital,@Value("${MARKETAI_RISK:250}") double risk,@Value("${MARKETAI_DAILY_LOSS:2000}") double loss,@Value("${MARKETAI_DAILY_TRADES:5}") int trades){if(!Double.isFinite(capital)||!Double.isFinite(risk)||!Double.isFinite(loss)||capital<=0||risk<=0||loss<risk||trades<=0)throw new IllegalArgumentException("Invalid risk limits");this.capital=capital;this.risk=risk;this.loss=loss;this.trades=trades;}
 /** Same checks, but the risk is measured to the trade's own stop (stopRatio = stop / entry). */
 public boolean allowed(double price,double original,int qty,double funds,double pnl,double stopRatio){return why(price,original,qty,funds,pnl,stopRatio)==null;}
 /** null when the order is allowed, otherwise the first reason it is not, in plain words. */
 public String why(double price,double original,int qty,double funds,double pnl,double stopRatio){
  if(!(stopRatio>0&&stopRatio<1))return "Invalid stop-loss level";
  if(!(Double.isFinite(price)&&Double.isFinite(original)&&Double.isFinite(funds)&&Double.isFinite(pnl)&&price>0&&original>0&&qty>0))return "Price or Upstox account data unavailable";
  double moved=Math.abs(price-original)/original;
  if(moved>.005)return String.format(java.util.Locale.ROOT,"The ask moved %.1f%% since the recommendation (%.2f to %.2f); the limit is 0.5%%. Wait for a fresh recommendation.",moved*100,original,price);
  double value=price*qty;
  if(value>funds)return String.format(java.util.Locale.ROOT,"Upstox has INR %.0f available; this order needs INR %.0f",funds,value);
  if(value>capital)return String.format(java.util.Locale.ROOT,"Order value INR %.0f is above your risk capital of INR %.0f",value,capital);
  double toStop=value*(1-stopRatio),room=Math.min(risk,loss+pnl);
  if(toStop>room)return String.format(java.util.Locale.ROOT,"Risk to the stop-loss is INR %.0f; only INR %.0f is allowed now",toStop,room);
  return null;
 }
 public boolean allowed(double price,double original,int qty,double funds,double pnl){return Double.isFinite(price)&&Double.isFinite(original)&&Double.isFinite(funds)&&Double.isFinite(pnl)&&price>0&&original>0&&qty>0&&Math.abs(price-original)/original<=.005&&price*qty<=Math.min(capital,funds)&&price*qty*.05<=Math.min(risk,loss+pnl);}
}
